import CoreAPI
import CoreModel
import Foundation

/// What cannot be derived (4.5): attempts, accepted ids and what is still to do for them, manual requests, and the choices about
/// backup. Every call that writes is one transaction, on disk when it returns. Everything belongs to an account.
public final class Journal: Sendable {
  private let file: JournalFile
  private let steps: Steps
  /// Moves with every change.
  let version = LiveValue<Int64>(0)

  private init(_ file: JournalFile, _ steps: @escaping Steps) {
    self.file = file
    self.steps = steps
  }

  /// In a folder of `CoreDatabase.prepareFolder`.
  public static func open(path: String) async throws -> Journal { try await open(path: path, durable: true) { _ in } }

  static func open(path: String, durable: Bool, steps: @escaping Steps) async throws -> Journal {
    let file = JournalFile()
    try await file.open(path, durable: durable)
    return Journal(file, steps)
  }

  private func write<T: Sendable>(_ what: String, _ body: @Sendable (JournalSql) throws -> T) async throws -> T {
    await steps("journal \(what): before")
    let (result, changed) = try await file.write(body)
    if changed { version.update { $0 += 1 } }
    await steps("journal \(what): after")
    return result
  }

  public func close() async { await file.close() }

  /// As on a disk that is full, for tests.
  func limit(full: Bool) async throws { try await file.limit(full: full) }

  // The account

  func settings(_ account: AccountKey) async throws -> BackupSettings {
    try await file.read { sql in
      try sql.single(
        "SELECT is_on, photos_on_cellular, videos_on_cellular FROM account WHERE user_id = ?1 AND local = ?2", account.userId,
        account.local
      ) { BackupSettings(isOn: $0.bool(0), rules: NetworkRules(photosOnCellular: $0.bool(1), videosOnCellular: $0.bool(2))) }
        ?? BackupSettings()
    }
  }

  func choose(_ account: AccountKey, _ settings: BackupSettings) async throws {
    try await write("choose") { sql in
      try sql.execute(
        "UPDATE account SET is_on = ?2, photos_on_cellular = ?3, videos_on_cellular = ?4 WHERE id = ?1", sql.account(account),
        settings.isOn, settings.rules.photosOnCellular, settings.rules.videosOnCellular
      )
    }
  }

  /// What every upload of this installation names as its device.
  func deviceId() async throws -> String {
    try await write("device id") { sql in
      try sql.execute("INSERT INTO install VALUES (1, ?1) ON CONFLICT DO NOTHING", UUID().uuidString.lowercased())
      return try sql.single("SELECT device_id FROM install") { $0.text(0) } ?? ""
    }
  }

  // Attempts

  /// What another process was sending when it ended. Nobody knows whether the server has it. A photo with which the process
  /// ended time and again has to let others go first, in case it is why.
  func recover(_ account: AccountKey, now: Int64) async throws {
    try await write("recover") { sql in
      let id = try sql.known(account)
      let left = try sql.query(
        "SELECT device, tries FROM attempt WHERE account = ?1 AND phase IN ('reading', 'video', 'sending')", id
      ) { ($0.text(0), $0.int(1) + 1) }
      for (device, tries) in left {
        try sql.execute(
          "UPDATE attempt SET phase = 'checking', tries = ?3, failed_at = ?4, next_at = ?5 WHERE account = ?1 AND device = ?2",
          id, device,
          tries, now, tries < deaths ? now : now + Backoff.wait(tries - deaths + 1)
        )
      }
    }
  }

  func attempts(_ account: AccountKey) async throws -> [Attempt] {
    try await file.read { try $0.query("\(attemptColumns) WHERE account = ?1", $0.known(account), row: attemptRow) }
  }

  func attempts(_ account: AccountKey, _ keys: [DeviceKey]) async throws -> [Attempt?] {
    try await file.read { sql in
      let id = try sql.known(account)
      return try keys.map { try sql.attempt(id, $0) }
    }
  }

  /// Before it is read, and before the first byte of a file goes out. The tries of another version count no more, its changes do.
  func sending(
    _ account: AccountKey, _ key: DeviceKey, _ version: DeviceVersion, sha1: Data?, _ phase: AttemptPhase, request: String
  ) async throws {
    try await write(phase.rawValue) { sql in
      try sql.execute(
        """
        INSERT INTO attempt VALUES (?1, ?2, ?3, ?4, ?5, ?6, 0, 0, 0, 0, NULL, NULL)
        ON CONFLICT (account, device) DO UPDATE SET version = ?3, sha1 = ?4, request_id = ?5, phase = ?6,
          tries = CASE WHEN version = ?3 THEN tries ELSE 0 END
        """, sql.account(account), key.localIdentifier, text(version), sha1, request, phase.rawValue
      )
    }
  }

  /// The photo was on the server without its video, and has it now. If no sync says so, it is looked at again later.
  func attached(_ account: AccountKey, _ key: DeviceKey, now: Int64) async throws {
    try await write("attached") { sql in
      let id = try sql.known(account)
      guard let before = try sql.attempt(id, key) else { return }
      try sql.execute(
        """
        UPDATE attempt SET phase = 'attached', tries = ?3, failed_at = ?4, next_at = ?5, error = NULL, detail = NULL
        WHERE account = ?1 AND device = ?2
        """, id, key.localIdentifier, before.tries + 1, now, now + Backoff.wait(before.tries + 1, from: attachedWait)
      )
    }
  }

  /// It did not work. `phase` says whether the server may have it all the same; `wait` gets the number of tries and of changes.
  func failed(
    _ account: AccountKey, _ key: DeviceKey, _ version: DeviceVersion, sha1: Data?, phase: AttemptPhase, _ error: UploadError,
    _ detail: String?, now: Int64, wait: @Sendable (_ tries: Int, _ changes: Int) -> Int64
  ) async throws {
    try await write("failed") { sql in
      let id = try sql.account(account)
      let before = try sql.attempt(id, key)
      let tries = (before?.version == version ? before?.tries ?? 0 : 0) + 1
      let changes = (before?.changes ?? 0) + (error == .changed ? 1 : 0)
      try sql.execute(
        """
        INSERT INTO attempt VALUES (?1, ?2, ?3, ?4, '', ?5, ?6, ?7, ?8, ?9, ?10, ?11)
        ON CONFLICT (account, device) DO UPDATE SET version = ?3, sha1 = ?4, phase = ?5, tries = ?6, changes = ?7, failed_at = ?8,
          next_at = ?9, error = ?10, detail = ?11
        """, id, key.localIdentifier, text(version), sha1, phase.rawValue, tries, changes, now, now + wait(tries, changes),
        error.rawValue, detail
      )
    }
  }

  /// Given up for a reason that is nobody's fault: not counted, and asked about before it is sent again.
  func withdrawn(_ account: AccountKey, _ key: DeviceKey) async throws {
    try await write("withdrawn") { sql in
      let id = try sql.known(account)
      // Nothing of it went out, and nothing is known of it.
      try sql.execute(
        "DELETE FROM attempt WHERE account = ?1 AND device = ?2 AND phase = 'reading' AND tries = 0 AND changes = 0", id,
        key.localIdentifier
      )
      try sql.execute(
        "UPDATE attempt SET phase = 'checking' WHERE account = ?1 AND device = ?2 AND phase IN ('reading', 'video', 'sending')",
        id,
        key.localIdentifier
      )
    }
  }

  /// Tries of long ago, of photos that are gone. One that still waits begins anew. Not those of which nobody knows whether the
  /// server has the photo: what is to be done after an upload hangs on them, and a withdrawn one has no time at all.
  func prune(_ account: AccountKey, before: Int64) async throws {
    try await write("prune") { sql in
      try sql.execute(
        """
        DELETE FROM attempt
        WHERE account = ?1 AND phase NOT IN ('reading', 'video', 'sending', 'checking') AND failed_at < ?2 AND next_at < ?2
        """, sql.known(account), before
      )
    }
  }

  /// There is nothing to do for them any more.
  func forget(_ account: AccountKey, _ keys: [DeviceKey]) async throws {
    try await write("forget") { sql in
      let id = try sql.known(account)
      for key in keys {
        try sql.execute(
          "DELETE FROM attempt WHERE account = ?1 AND device = ?2 AND phase NOT IN ('reading', 'video', 'sending')", id,
          key.localIdentifier
        )
      }
    }
  }

  /// The user wants them tried again now.
  func retryFailed(_ account: AccountKey) async throws {
    try await write("retry") { sql in
      let id = try sql.known(account)
      try sql.execute("UPDATE attempt SET next_at = 0, failed_at = 0, tries = 0, changes = 0 WHERE account = ?1", id)
      try sql.execute("UPDATE manual SET state = 'waiting', error = NULL, detail = NULL WHERE account = ?1", id)
    }
  }

  // Accepted

  func accepted(_ account: AccountKey) async throws -> [Accepted] {
    try await file.read { try $0.query("\(acceptedColumns) WHERE account = ?1", $0.known(account), row: acceptedRow) }
  }

  func accepted(_ account: AccountKey, _ sha1s: [Data]) async throws -> [Accepted?] {
    try await file.read { sql in
      let id = try sql.known(account)
      return try sha1s.map { try sql.single("\(acceptedColumns) WHERE account = ?1 AND sha1 = ?2", id, $0, row: acceptedRow) }
    }
  }

  /// The server has these bytes, as `accepted` says: the attempts of `keys` are over, what is to do for it is written down, and
  /// the manual requests for `keys` are answered. Returns those.
  @discardableResult
  func accept(_ account: AccountKey, _ accepted: Accepted, _ keys: [DeviceKey], _ followups: [Followup]) async throws
    -> [ManualRequest]
  {
    try await write("accept") { sql in
      let id = try sql.account(account)
      try sql.execute(
        """
        INSERT INTO accepted VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, NULL)
        ON CONFLICT (account, sha1) DO UPDATE SET remote_id = ?3, relation = ?4, trashed = ?5, accepted_at = ?6, synced_at = ?7,
          absent_at = NULL
        """, id, accepted.sha1, accepted.id, accepted.relation.rawValue, accepted.isTrashed, accepted.acceptedAt,
        accepted.syncedAt
      )
      for followup in followups {
        let (kind, device, target) = switch followup {
        case let .remember(key): ("remember", key.localIdentifier, Data())
        case let .stack(previous): ("stack", "", previous)
        }
        try sql.execute(
          """
          INSERT INTO followup (account, sha1, remote_id, kind, device, target) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
          ON CONFLICT DO NOTHING
          """, id, accepted.sha1, accepted.id, kind, device, target
        )
      }
      return try keys.flatMap { key in
        try sql.execute("DELETE FROM attempt WHERE account = ?1 AND device = ?2", id, key.localIdentifier)
        let asked = try sql.query("\(manualColumns) WHERE account = ?1 AND device = ?2", id, key.localIdentifier, row: manualRow)
        try sql.execute("DELETE FROM manual WHERE account = ?1 AND device = ?2", id, key.localIdentifier)
        return asked
      }
    }
  }

  func resolve(_ account: AccountKey, _ sha1: Data, _ relation: Relation, isTrashed: Bool) async throws {
    try await write("resolve") { sql in
      try sql.execute(
        "UPDATE accepted SET relation = ?3, trashed = ?4 WHERE account = ?1 AND sha1 = ?2", sql.known(account), sha1,
        relation.rawValue,
        isTrashed
      )
    }
  }

  /// Not in a complete sync that ended at `at`; nil: it is there again.
  func absent(_ account: AccountKey, _ sha1s: [Data], at: Int64?) async throws {
    try await write("absent") { sql in
      let id = try sql.known(account)
      for sha1 in sha1s { try sql.execute("UPDATE accepted SET absent_at = ?3 WHERE account = ?1 AND sha1 = ?2", id, sha1, at) }
    }
  }

  /// A sync says it, or the server does not have it any more.
  func settled(_ account: AccountKey, _ sha1s: [Data]) async throws {
    try await write("settled") { sql in
      let id = try sql.known(account)
      for sha1 in sha1s { try sql.execute("DELETE FROM accepted WHERE account = ?1 AND sha1 = ?2", id, sha1) }
    }
  }

  // Follow-ups

  func followups(_ account: AccountKey) async throws -> [PendingFollowup] {
    try await file.read { sql in
      try sql.query(
        """
        SELECT id, sha1, remote_id, kind, device, target, tries, failed_at, next_at FROM followup WHERE account = ?1 ORDER BY id
        """, sql.known(account)
      ) { row in
        PendingFollowup(
          row: row.long(0), sha1: row.blob(1), remote: row.id(2),
          what: row.text(3) == "remember" ? .remember(DeviceKey(row.text(4))) : .stack(previous: row.blob(5)), tries: row.int(6),
          failedAt: row.long(7), nextAt: row.long(8)
        )
      }
    }
  }

  func followupDone(_ row: Int64) async throws {
    try await write("follow-up done") { try $0.execute("DELETE FROM followup WHERE id = ?1", row) }
  }

  func followupFailed(_ row: Int64, now: Int64, nextAt: Int64) async throws {
    try await write("follow-up failed") {
      try $0.execute("UPDATE followup SET tries = tries + 1, failed_at = ?2, next_at = ?3 WHERE id = ?1", row, now, nextAt)
    }
  }

  // What the user asked for

  /// In the order they were asked for. A photo that is asked for again is one request, and one that waits for another try is
  /// tried now.
  func request(_ account: AccountKey, _ photos: [(key: DeviceKey, name: String, type: DeviceAssetType)]) async throws
    -> [ManualRequest]
  {
    try await write("request") { sql in
      let id = try sql.account(account)
      return try photos.compactMap { photo in
        try sql.execute(
          """
          INSERT INTO manual (account, device, name, video, state) VALUES (?1, ?2, ?3, ?4, 'waiting')
          ON CONFLICT (account, device) DO UPDATE SET state = 'waiting', error = NULL, detail = NULL
          """, id, photo.key.localIdentifier, photo.name, photo.type == .video
        )
        try sql.execute(
          "UPDATE attempt SET next_at = 0, failed_at = 0 WHERE account = ?1 AND device = ?2", id, photo.key.localIdentifier)
        return try sql.single(
          "\(manualColumns) WHERE account = ?1 AND device = ?2", id, photo.key.localIdentifier, row: manualRow)
      }
    }
  }

  func manual(_ account: AccountKey) async throws -> [ManualRequest] {
    try await file.read { try $0.query("\(manualColumns) WHERE account = ?1 ORDER BY id", $0.known(account), row: manualRow) }
  }

  func isRequested(_ account: AccountKey, _ key: DeviceKey) async throws -> Bool {
    try await file.read {
      try $0.single(
        "SELECT 1 FROM manual WHERE account = ?1 AND device = ?2 AND state = 'waiting'", $0.known(account), key.localIdentifier,
        row: { _ in true }
      ) ?? false
    }
  }

  func manualFailed(_ account: AccountKey, _ key: DeviceKey, _ error: UploadError, _ detail: String?) async throws {
    try await write("manual failed") { sql in
      try sql.execute(
        "UPDATE manual SET state = 'failed', error = ?3, detail = ?4 WHERE account = ?1 AND device = ?2", sql.known(account),
        key.localIdentifier, error.rawValue, detail
      )
    }
  }

  /// Returns the photos of those that were there.
  @discardableResult
  func cancelManual(_ account: AccountKey, _ ids: [Int64]) async throws -> [DeviceKey] {
    try await write("cancel") { sql in
      let account = try sql.known(account)
      return try ids.compactMap { id in
        let device = try sql.single("SELECT device FROM manual WHERE id = ?1 AND account = ?2", id, account) { $0.text(0) }
        try sql.execute("DELETE FROM manual WHERE id = ?1 AND account = ?2", id, account)
        return device.map { DeviceKey($0) }
      }
    }
  }
}

/// What the end of a session clears of the journal (Android 4.4, rule 9): that backup is on. The rest belongs to the account and
/// waits for it.
public func endBackup(_ journal: Journal) -> SessionEndHook {
  SessionEndHook { account, reason in
    guard reason.clears.contains(.backupSwitch) else { return }
    var settings = try await journal.settings(account)
    settings.isOn = false
    try await journal.choose(account, settings)
  }
}

/// How often a process may end during one upload before that upload has to wait.
private let deaths = 3

/// When a video that was attached is looked for again.
private let attachedWait: Int64 = 3_600_000

extension JournalSql {
  fileprivate func account(_ account: AccountKey) throws -> Int64 {
    let known = try known(account)
    if known >= 0 { return known }
    return try long("INSERT INTO account (user_id, local) VALUES (?1, ?2) RETURNING id", account.userId, account.local)
  }

  /// -1 for one nothing was written of.
  fileprivate func known(_ account: AccountKey) throws -> Int64 {
    try single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", account.userId, account.local) { $0.long(0) } ?? -1
  }

  fileprivate func attempt(_ account: Int64, _ key: DeviceKey) throws -> Attempt? {
    try single("\(attemptColumns) WHERE account = ?1 AND device = ?2", account, key.localIdentifier, row: attemptRow)
  }
}

private let attemptColumns = """
  SELECT device, version, sha1, phase, tries, changes, failed_at, next_at, error, detail FROM attempt
  """

private func attemptRow(_ row: JournalRow) -> Attempt {
  Attempt(
    device: DeviceKey(row.text(0)), version: version(row.text(1)), sha1: row.blobOrNil(2),
    phase: AttemptPhase(rawValue: row.text(3)) ?? .checking, tries: row.int(4), changes: row.int(5), failedAt: row.long(6),
    nextAt: row.long(7), error: row.textOrNil(8).flatMap { UploadError(rawValue: $0) }, detail: row.textOrNil(9)
  )
}

private let acceptedColumns = "SELECT sha1, remote_id, relation, trashed, accepted_at, synced_at, absent_at FROM accepted"

private func acceptedRow(_ row: JournalRow) -> Accepted {
  Accepted(
    sha1: row.blob(0), id: row.id(1), relation: Relation(rawValue: row.text(2)) ?? .unknown, isTrashed: row.bool(3),
    acceptedAt: row.long(4), syncedAt: row.longOrNil(5), absentAt: row.longOrNil(6)
  )
}

private let manualColumns = "SELECT id, device, name, video, state, error, detail FROM manual"

private func manualRow(_ row: JournalRow) -> ManualRequest {
  ManualRequest(
    id: row.long(0), device: DeviceKey(row.text(1)), name: row.text(2), type: row.bool(3) ? .video : .image,
    isFailed: row.text(4) == "failed", error: row.textOrNil(5).flatMap { UploadError(rawValue: $0) }, detail: row.textOrNil(6)
  )
}

/// The same text for the same version, always.
private func text(_ version: DeviceVersion) -> String {
  let encoder = JSONEncoder()
  encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
  return (try? encoder.encode(version)).map { String(decoding: $0, as: UTF8.self) } ?? ""
}

/// One that cannot be read is nobody's version.
private func version(_ text: String) -> DeviceVersion {
  (try? JSONDecoder().decode(DeviceVersion.self, from: Data(text.utf8)))
    ?? DeviceVersion(adjustedAt: nil, createdAt: .min, width: nil, height: nil, resourceName: "")
}
