import CoreAPI
import CoreModel
import Foundation

/// What cannot be derived: attempts, accepted ids and what is still to do for them, manual requests, and the choices about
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

  private func read<T: Sendable>(_ body: @Sendable (JournalSql) throws -> T) async throws -> T { try await file.read(body) }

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
        "SELECT is_on, photos_on_cellular, videos_on_cellular, sync_albums FROM account WHERE user_id = ?1 AND local = ?2",
        account.userId, account.local
      ) {
        BackupSettings(
          isOn: $0.bool(0), rules: NetworkRules(photosOnCellular: $0.bool(1), videosOnCellular: $0.bool(2)), syncAlbums: $0.bool(3)
        )
      } ?? BackupSettings()
    }
  }

  func choose(_ account: AccountKey, _ settings: BackupSettings, now: Int64 = 0) async throws {
    try await write("choose") { sql in
      try sql.execute(
        """
        UPDATE account SET photos_on_cellular = ?3, videos_on_cellular = ?4, is_on = ?2, sync_albums = ?6,
          on_since = CASE WHEN NOT ?2 THEN NULL WHEN is_on = 1 THEN coalesce(on_since, ?5) ELSE ?5 END
        WHERE id = ?1
        """, sql.account(account), settings.isOn, settings.rules.photosOnCellular, settings.rules.videosOnCellular, now,
        settings.syncAlbums
      )
      // Off: what was still to go into albums goes nowhere.
      if !settings.syncAlbums {
        try sql.execute("DELETE FROM followup WHERE account = ?1 AND kind = 'albums'", sql.account(account))
      }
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

  /// The user wants these tried again now, whatever failed of them.
  func retry(_ account: AccountKey, _ keys: [DeviceKey]) async throws {
    try await write("retry some") { sql in
      let id = try sql.known(account)
      for key in keys {
        try sql.execute(
          "UPDATE attempt SET next_at = 0, failed_at = 0, tries = 0, changes = 0 WHERE account = ?1 AND device = ?2", id,
          key.localIdentifier
        )
      }
    }
  }

  // Live Photos backed up without their motion

  /// For these versions: what was tried of them is over, and they go without their video.
  func withoutMotion(_ account: AccountKey, _ photos: [(key: DeviceKey, version: DeviceVersion)], now: Int64) async throws {
    try await write("without motion") { sql in
      let id = try sql.account(account)
      for photo in photos {
        try sql.execute(
          "INSERT OR REPLACE INTO without_motion VALUES (?1, ?2, ?3, ?4)", id, photo.key.localIdentifier, text(photo.version), now
        )
        try sql.execute("DELETE FROM attempt WHERE account = ?1 AND device = ?2", id, photo.key.localIdentifier)
      }
    }
  }

  /// The version each was chosen for.
  func withoutMotion(_ account: AccountKey) async throws -> [DeviceKey: DeviceVersion] {
    try await file.read { sql in
      let rows = try sql.query("SELECT device, version FROM without_motion WHERE account = ?1", sql.known(account)) {
        (DeviceKey($0.text(0)), CoreBackup.version($0.text(1)))
      }
      return Dictionary(rows) { _, last in last }
    }
  }

  // Kept off the server

  /// The user chose that these are never uploaded again. What was tried of them is over.
  func keepOff(_ account: AccountKey, _ keys: [DeviceKey], now: Int64) async throws {
    try await write("keep off") { sql in
      let id = try sql.account(account)
      for key in keys {
        try sql.execute("INSERT OR IGNORE INTO kept_off VALUES (?1, ?2, ?3)", id, key.localIdentifier, now)
        try sql.execute("DELETE FROM attempt WHERE account = ?1 AND device = ?2", id, key.localIdentifier)
      }
    }
  }

  func allowAgain(_ account: AccountKey, _ keys: [DeviceKey]) async throws {
    try await write("allow again") { sql in
      let id = try sql.known(account)
      for key in keys { try sql.execute("DELETE FROM kept_off WHERE account = ?1 AND device = ?2", id, key.localIdentifier) }
    }
  }

  /// The last chosen first.
  func keptOff(_ account: AccountKey) async throws -> [DeviceKey] {
    try await file.read { sql in
      try sql.query(
        "SELECT device FROM kept_off WHERE account = ?1 ORDER BY kept_at DESC, device", sql.known(account)
      ) { DeviceKey($0.text(0)) }
    }
  }

  // Accepted

  func accepted(_ account: AccountKey) async throws -> [Accepted] {
    try await file.read { try $0.query("\(acceptedColumns) WHERE account = ?1", $0.known(account), row: acceptedRow) }
  }

  /// When the server last accepted an upload of the account, epoch milliseconds: the Backup widget's "Backed up 4 min ago".
  public func lastAccepted(_ account: AccountKey) async throws -> Int64? {
    try await file.read { sql in
      try sql.single("SELECT max(accepted_at) FROM accepted WHERE account = ?1", try sql.known(account)) { $0.isNull(0) ? nil : $0.long(0) } ?? nil
    }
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
  func accept(
    _ account: AccountKey, _ accepted: Accepted, _ keys: [DeviceKey], _ followups: [Followup], handed: String? = nil
  ) async throws -> [ManualRequest] {
    try await write("accept") { sql in
      let id = try sql.account(account)
      if let handed { try sql.execute("DELETE FROM handed WHERE id = ?1", handed) }
      try sql.execute(
        """
        INSERT INTO accepted VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, NULL)
        ON CONFLICT (account, sha1) DO UPDATE SET remote_id = ?3, relation = ?4, trashed = ?5, accepted_at = ?6, synced_at = ?7,
          absent_at = NULL
        """, id, accepted.sha1, accepted.id, accepted.relation.rawValue, accepted.isTrashed, accepted.acceptedAt,
        accepted.syncedAt
      )
      let syncsAlbums = try sql.single("SELECT sync_albums FROM account WHERE id = ?1", id) { $0.bool(0) } ?? false
      for followup in followups {
        let (kind, device, target) = switch followup {
        case let .remember(key): ("remember", key.localIdentifier, Data())
        case let .stack(previous): ("stack", "", previous)
        case let .albums(key): ("albums", key.localIdentifier, Data())
        }
        // Decided in the write that accepts it: one that is turned off in between finds nothing to drop.
        if kind == "albums", !syncsAlbums { continue }
        try sql.execute(
          """
          INSERT INTO followup (account, sha1, remote_id, kind, device, target) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
          ON CONFLICT DO NOTHING
          """, id, accepted.sha1, accepted.id, kind, device, target
        )
      }
      // What waits for these bytes to go into an album or a space has them now, whatever else is done for the photo.
      var devices = keys
      for followup in followups {
        if case let .remember(key) = followup { devices.append(key) }
        if case let .albums(key) = followup { devices.append(key) }
      }
      for key in Set(devices) {
        try sql.execute(
          """
          UPDATE collection SET remote_id = ?3, tries = 0, failed_at = 0, next_at = 0
          WHERE account = ?1 AND device = ?2 AND remote_id IS NULL
          """, id, key.localIdentifier, accepted.id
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
          what: followup(row.text(3), device: DeviceKey(row.text(4)), target: row.blob(5)), tries: row.int(6),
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
      return try photos.compactMap { try sql.request(id, $0) }
    }
  }

  /// As `request`, and each of them is put into `target` once the server has it, also after the app was started again.
  func request(
    _ account: AccountKey, _ photos: [(key: DeviceKey, name: String, type: DeviceAssetType)], into target: CollectionTarget
  ) async throws -> [ManualRequest] {
    try await write("request into") { sql in
      let id = try sql.account(account)
      return try photos.compactMap { photo in
        // Asked again: tried again, also where the server refused it before.
        try sql.execute(
          """
          INSERT INTO collection (account, device, name, target) VALUES (?1, ?2, ?3, ?4)
          ON CONFLICT (account, device, target) DO UPDATE SET name = ?3, tries = 0, failed_at = 0, next_at = 0, given_up = 0,
            detail = NULL
          """, id, photo.key.localIdentifier, photo.name, target.journalText
        )
        return try sql.request(id, photo)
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
        // Not uploaded, so it goes into nothing either.
        if let device {
          try sql.execute("DELETE FROM collection WHERE account = ?1 AND device = ?2 AND remote_id IS NULL", account, device)
        }
        return device.map { DeviceKey($0) }
      }
    }
  }
}

// What is to go into albums and spaces

extension Journal {
  /// In the order they were asked for; of one target, or of all.
  func collection(_ account: AccountKey, into target: CollectionTarget? = nil) async throws -> [CollectionRequest] {
    try await read { sql in
      let id = try sql.known(account)
      if let target {
        return try sql.query(
          "\(collectionColumns) WHERE account = ?1 AND target = ?2 ORDER BY id", id, target.journalText, row: collectionRow)
      }
      return try sql.query("\(collectionColumns) WHERE account = ?1 ORDER BY id", id, row: collectionRow)
    }
  }

  /// They are there, or nobody wants them there any more.
  func collectionDone(_ ids: [Int64]) async throws {
    if ids.isEmpty { return }
    try await write("collection done") { sql in for id in ids { try sql.execute("DELETE FROM collection WHERE id = ?1", id) } }
  }

  func collectionFailed(_ ids: [Int64], now: Int64, wait: @Sendable (_ tries: Int) -> Int64) async throws {
    if ids.isEmpty { return }
    try await write("collection failed") { sql in
      for id in ids {
        let tries = (try sql.single("SELECT tries FROM collection WHERE id = ?1", id) { $0.int(0) } ?? 0) + 1
        try sql.execute(
          "UPDATE collection SET tries = ?2, failed_at = ?3, next_at = ?4 WHERE id = ?1", id, tries, now, now + wait(tries))
      }
    }
  }

  /// The server will not have it there. It shows as failed until the user forgets it or asks again.
  func collectionRefused(_ ids: [Int64], _ detail: String?) async throws {
    if ids.isEmpty { return }
    try await write("collection refused") { sql in
      for id in ids { try sql.execute("UPDATE collection SET given_up = 1, detail = ?2 WHERE id = ?1", id, detail) }
    }
  }
}

// What the system sends, and what runs without a screen

extension Journal {
  /// Before the system is given the file. Nobody knows how it ends until the system says so.
  func hand(_ file: HandedFile) async throws {
    try await write("hand") { sql in
      let id = try sql.account(file.account), device = file.device.localIdentifier
      try sql.execute(
        """
        INSERT INTO attempt VALUES (?1, ?2, ?3, ?4, ?5, 'checking', 0, 0, 0, 0, NULL, NULL)
        ON CONFLICT (account, device) DO UPDATE SET version = ?3, sha1 = ?4, request_id = ?5, phase = 'checking',
          tries = CASE WHEN version = ?3 THEN tries ELSE 0 END
        """, id, device, text(file.version), file.sha1, file.id
      )
      try sql.execute(
        "INSERT INTO handed VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)", file.id, id, device,
        text(file.version), file.sha1, file.sent, file.part.rawValue, file.previous, file.size, file.type == .video,
        file.kind == .manual, file.onAnyNetwork, file.beganAt
      )
    }
  }

  func handed(_ account: AccountKey) async throws -> [HandedFile] {
    try await read { sql in
      try sql.query("\(handedColumns) WHERE h.account = ?1 ORDER BY h.began_at", sql.known(account), row: handedRow)
    }
  }

  /// Of every account.
  func handedIds() async throws -> Set<String> {
    try await read { Set(try $0.query("SELECT id FROM handed") { $0.text(0) }) }
  }

  func handed(_ id: String) async throws -> HandedFile? {
    try await read { try $0.single("\(handedColumns) WHERE h.id = ?1", id, row: handedRow) }
  }

  /// The system has them no more. Their photos are asked about before they are sent again.
  func takeBack(_ ids: [String]) async throws {
    if ids.isEmpty { return }
    try await write("take back") { sql in for id in ids { try sql.execute("DELETE FROM handed WHERE id = ?1", id) } }
  }

  func runBegan(_ account: AccountKey, _ kind: RunKind, conditions: String, now: Int64) async throws -> Int64 {
    try await write("run") { sql in
      let id = try sql.account(account)
      try sql.execute(
        "DELETE FROM run WHERE account = ?1 AND id <= (SELECT max(id) FROM run WHERE account = ?1) - ?2", id, keptRuns)
      return try sql.long(
        "INSERT INTO run (account, kind, began_at, conditions) VALUES (?1, ?2, ?3, ?4) RETURNING id", id, kind.rawValue, now,
        conditions
      )
    }
  }

  func runEnded(_ run: Int64, _ end: RunEnd, _ result: RunResult, now: Int64) async throws {
    try await write("run ended") { sql in
      try sql.execute(
        "UPDATE run SET ended_at = ?2, why = ?3, detail = ?4, uploaded = ?5, handed = ?6, failed = ?7 WHERE id = ?1", run, now,
        end.why.rawValue, end.detail, result.uploaded, result.handed, result.failed
      )
    }
  }

  /// Those of another process that nobody ended.
  func runsDied(before id: Int64) async throws {
    try await write("runs died") { try $0.execute("UPDATE run SET why = 'died' WHERE why IS NULL AND id < ?1", id) }
  }

  /// The newest first.
  func runs(_ account: AccountKey, limit: Int) async throws -> [BackgroundRun] {
    try await read { sql in
      try sql.query(
        """
        SELECT id, kind, began_at, conditions, ended_at, why, detail, uploaded, handed, failed FROM run WHERE account = ?1
        ORDER BY id DESC LIMIT ?2
        """, sql.known(account), limit
      ) { row in
        BackgroundRun(
          id: row.long(0), kind: RunKind(rawValue: row.text(1)) ?? .refresh, beganAt: row.long(2), conditions: row.text(3),
          endedAt: row.longOrNil(4),
          end: row.textOrNil(5).map { RunEnd(RunEnded(rawValue: $0) ?? .failed, row.textOrNil(6)) }, uploaded: row.int(7),
          handed: row.int(8), failed: row.int(9)
        )
      }
    }
  }

  func good(_ account: AccountKey, at: Int64) async throws {
    try await write("good") { try $0.execute("UPDATE account SET good_at = ?2 WHERE id = ?1", $0.account(account), at) }
  }

  /// When all was last backed up, and since when backup is on.
  func health(_ account: AccountKey) async throws -> (goodAt: Int64?, onSince: Int64?) {
    try await read { sql in
      try sql.single("SELECT good_at, on_since FROM account WHERE id = ?1", sql.known(account)) {
        ($0.longOrNil(0), $0.longOrNil(1))
      } ?? (nil, nil)
    }
  }
}

private func followup(_ kind: String, device: DeviceKey, target: Data) -> Followup {
  switch kind {
  case "remember": .remember(device)
  case "albums": .albums(device)
  default: .stack(previous: target)
  }
}

/// How many runs are remembered for each account.
private let keptRuns = 100

private let handedColumns = """
  SELECT h.id, a.user_id, a.local, h.device, h.version, h.sha1, h.sent, h.part, h.previous, h.size, h.video, h.manual,
    h.any_network, h.began_at
  FROM handed h JOIN account a ON a.id = h.account
  """

private func handedRow(_ row: JournalRow) -> HandedFile {
  HandedFile(
    id: row.text(0), account: AccountKey(userId: row.id(1), local: row.text(2)), device: DeviceKey(row.text(3)),
    version: version(row.text(4)), sha1: row.blob(5), sent: row.blob(6), part: OriginalPart(rawValue: row.text(7)) ?? .photo,
    previous: row.blobOrNil(8), size: row.long(9), type: row.bool(10) ? .video : .image,
    kind: row.bool(11) ? .manual : .automatic, onAnyNetwork: row.bool(12), beganAt: row.long(13)
  )
}

/// What the end of a session clears of the journal: that backup is on. The rest belongs to the account and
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

private let collectionColumns = """
  SELECT id, device, name, target, remote_id, tries, failed_at, next_at, given_up, detail FROM collection
  """

/// A target that cannot be read is one nothing is put into: such a row is only ever forgotten.
private func collectionRow(_ row: JournalRow) -> CollectionRequest {
  CollectionRequest(
    id: row.long(0), device: DeviceKey(row.text(1)), name: row.text(2), target: CollectionTarget(journalText: row.text(3)),
    remote: row.idOrNil(4), tries: row.int(5), failedAt: row.long(6), nextAt: row.long(7), isRefused: row.bool(8),
    detail: row.textOrNil(9)
  )
}

extension JournalSql {
  fileprivate func request(_ account: Int64, _ photo: (key: DeviceKey, name: String, type: DeviceAssetType)) throws -> ManualRequest? {
    try execute(
      """
      INSERT INTO manual (account, device, name, video, state) VALUES (?1, ?2, ?3, ?4, 'waiting')
      ON CONFLICT (account, device) DO UPDATE SET state = 'waiting', error = NULL, detail = NULL
      """, account, photo.key.localIdentifier, photo.name, photo.type == .video
    )
    try execute("UPDATE attempt SET next_at = 0, failed_at = 0 WHERE account = ?1 AND device = ?2", account, photo.key.localIdentifier)
    return try single("\(manualColumns) WHERE account = ?1 AND device = ?2", account, photo.key.localIdentifier, row: manualRow)
  }
}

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
