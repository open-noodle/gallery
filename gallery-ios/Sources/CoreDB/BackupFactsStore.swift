import CoreAPI
import CoreModel
import Foundation

/// What the uploader asks, answered from the tables.
public struct DatabaseBackupFacts: BackupFacts {
  private let db: CoreDatabase

  public init(_ db: CoreDatabase) { self.db = db }

  public func changes() -> AsyncThrowingStream<Void, any Error> {
    db.observe([
      workStatement, countsStatement, assetStatement, "SELECT 1 FROM server_media_type", completedAtStatement, heldStatement,
    ]) { _ in }
  }

  public func work(_ session: Session, _ part: BackupPart, after: BackupCursor?, limit: Int) async throws -> BackupWork {
    try await db.read { sql in
      if part == .hashed { return try sql.backupWork(session, after: after, limit: limit) }
      guard try sql.isComplete(session) else { return .checking }
      let items = try sql.query(
        cloudStatement, session.account.userId, sql.accountId(session.account), after?.createdAt ?? .max, after?.row ?? .max,
        limit,
        row: backupItem
      )
      let last = items.count == limit ? items.last : nil
      return .page(items, next: last.map { BackupCursor(createdAt: $0.version.createdAt, row: $0.row.low) })
    }
  }

  public func left(_ session: Session, after: BackupCursor?, limit: Int) async throws -> BackupWork {
    try await db.read { try $0.backupWork(session, after: after, limit: limit, hashedOnly: false) }
  }

  public func counts(
    _ session: Session, sha1s: [Data], keys: [DeviceKey]
  ) async throws -> (counts: BackupCounts, bySha1: [WaitingCounts], byKey: [Bool])? {
    try await db.read { sql in
      guard case let .known(counts) = try sql.backupSummary(session) else { return nil }
      let account = try sql.accountId(session.account), user = session.account.userId
      let bySha1 = try sha1s.map { sha1 in
        try sql.single(waitingBySha1, user, account, sha1) { row in
          var counts = WaitingCounts()
          counts.all = row.int(0)
          counts.inCloud = row.int(1)
          return counts
        } ?? WaitingCounts()
      }
      let byKey = try keys.map { try sql.single(waitingByKey, user, account, $0.localIdentifier) { $0.bool(0) } ?? false }
      return (counts, bySha1, byKey)
    }
  }

  public func isWork(_ session: Session, _ key: DeviceKey) async throws -> Bool {
    try await db.read { sql in
      guard try sql.isComplete(session) else { return false }
      return try sql.single(
        "SELECT 1 FROM device_asset d WHERE d.id = ?3 AND \(isWorkCondition)", session.account.userId,
        sql.accountId(session.account), key.localIdentifier, row: { _ in true }
      ) ?? false
    }
  }

  public func find(_ key: DeviceKey) async throws -> BackupItem? {
    try await db.read { try $0.single(findStatement, key.localIdentifier, row: backupItem) }
  }

  public func copies(_ session: Session, _ sha1s: [Data]) async throws -> [SyncedCopy] {
    try await db.read { sql in
      guard try sql.isComplete(session) else { return sha1s.map { _ in SyncedCopy(copy: .none, id: nil, video: nil) } }
      return try sha1s.map { try copy(sql, session, $0) }
    }
  }

  private func copy(_ sql: Sql, _ session: Session, _ sha1: Data) throws -> SyncedCopy {
    try sql.single(copyStatement, session.account.userId, sha1) { row in
      SyncedCopy(copy: row.bool(1) ? .trashed : row.bool(2) ? .locked : .untrashed, id: row.id(0), video: row.idOrNil(3))
    } ?? SyncedCopy(copy: .none, id: nil, video: nil)
  }

  public func burst(_ session: Session, of key: DeviceKey) async throws -> [BurstFrame]? {
    try await db.read { sql in
      guard try sql.isComplete(session),
            let burst = try sql.single("SELECT burst_id FROM device_asset WHERE id = ?1", key.localIdentifier, row: { $0.textOrNil(0) })
      else { return nil }
      guard let burst else { return [] }
      return try sql.query(burstStatement, burst) { ($0.text(0), $0.bool(1), $0.blobOrNil(2)) }.map { id, isCover, sha1 in
        let copy = try sha1.map { try copy(sql, session, $0) } ?? SyncedCopy(copy: .none, id: nil, video: nil)
        let stackCover = try copy.id.flatMap { try sql.single(stackCoverStatement, $0) { $0.id(0) } }
        return BurstFrame(device: DeviceKey(id), isCover: isCover, sha1: sha1, copy: copy, stackCover: stackCover)
      }
    }
  }

  public func assets(_ session: Session, _ ids: [RemoteId]) async throws -> [SyncedAsset?] {
    try await db.read { sql in
      guard try sql.isComplete(session) else { return ids.map { _ in nil } }
      return try ids.map { id in
        try sql.single(assetStatement, id) { row in
          SyncedAsset(
            id: id, owner: row.id(0), sha1: row.blob(1), isTrashed: row.bool(2), isLocked: row.bool(3), video: row.idOrNil(4)
          )
        }
      }
    }
  }

  public func selected(_ session: Session, after: BackupCursor?, limit: Int) async throws -> [SelectedPhoto] {
    try await db.read { sql in
      guard try sql.isComplete(session) else { return [] }
      return try sql.query(
        selectedStatement, session.account.userId, sql.accountId(session.account), after?.createdAt ?? .max, after?.row ?? .max,
        limit, row: selectedPhoto
      )
    }
  }

  public func selected(_ session: Session, keys: [DeviceKey]) async throws -> [SelectedPhoto?] {
    try await db.read { sql in
      guard try sql.isComplete(session) else { return keys.map { _ in nil } }
      let user = session.account.userId, account = try sql.accountId(session.account)
      return try keys.map { try sql.single(selectedByKey, user, account, $0.localIdentifier, row: selectedPhoto) }
    }
  }

  public func hasSelection(_ account: AccountKey) async throws -> Bool {
    try await db.read { sql in
      try sql.single(
        "SELECT 1 FROM device_album_choice WHERE account = ?1 AND selection = 'selected'", sql.accountId(account),
        row: { _ in true }
      ) ?? false
    }
  }

  public func albums(_ account: AccountKey, of keys: [DeviceKey]) async throws -> [[String]] {
    try await db.read { sql in
      guard let id = try sql.accountId(account) else { return keys.map { _ in [] } }
      return try keys.map { key in
        try sql.query(
          """
          SELECT a.name FROM device_asset d CROSS JOIN device_album_choice c JOIN device_album a ON a.id = c.album_id
          WHERE d.id = ?2 AND c.account = ?1 AND c.selection = 'selected' AND (
            a.kind = 'library' AND d.is_shared = 0
            OR EXISTS (SELECT 1 FROM device_album_asset m WHERE m.album_key = a.album_key AND m.row_key = d.row_key)
          )
          ORDER BY a.kind <> 'library', a.name
          """, id, key.localIdentifier
        ) { $0.text(0) }
      }
    }
  }

  public func linkedAlbums(_ session: Session, of keys: [DeviceKey]) async throws -> [[RemoteId]]? {
    try await db.read { try $0.linkedAlbums(session, of: keys) }
  }

  public func unlinkAlbum(_ session: Session, _ album: RemoteId) async throws {
    try await db.write { transaction in
      guard try transaction.sql.isCurrent(session) else { return }
      try transaction.unlinkAlbum(session.account, remote: album)
    }
  }

  public func acceptTypes(_ account: AccountKey, _ extensions: Set<String>?) async throws {
    let known = try await db.read { sql in
      try Set(sql.query("SELECT extension FROM server_media_type WHERE account = ?1", sql.accountId(account)) { $0.text(0) })
    }
    // The same list, asked for at every start, is no change.
    if known == extensions ?? [] { return }
    try await db.write { try $0.setServerMediaTypes(extensions, of: account) }
  }
}

extension DatabaseBackupFacts {
  public func deletedOnServer(_ session: Session) async throws -> [DeletedOnServer]? {
    try await db.read { try $0.deletedOnServer(session) }
  }
}

private let mine = "r.owner_id = ?1 AND r.mark = \(mark)"

let assetStatement = """
  SELECT r.owner_id, r.checksum, r.deleted_at IS NOT NULL, r.visibility = 'locked', r.live_photo_video_id
  FROM remote_asset r WHERE r.id = ?1 AND r.mark = \(mark)
  """

// Untrashed before locked before trashed, one with a video before one without.
let copyStatement = """
  SELECT r.id, r.deleted_at IS NOT NULL, r.visibility = 'locked', r.live_photo_video_id
  FROM remote_asset r WHERE r.checksum = ?2 AND \(mine)
  ORDER BY r.deleted_at IS NOT NULL, r.visibility = 'locked', r.live_photo_video_id IS NULL, r.id LIMIT 1
  """

let burstStatement = """
  SELECT id, burst_role = \(BurstPlace.Role.cover.rawValue), checksum FROM device_asset WHERE burst_id = ?1
  ORDER BY burst_role <> \(BurstPlace.Role.cover.rawValue), created_at, id
  """

let stackCoverStatement = "SELECT s.primary_asset_id FROM remote_asset r JOIN stack s ON s.id = r.stack_id WHERE r.id = ?1"

private let cloudStatement = """
  SELECT \(backupItemOf("NULL"))
  FROM device_asset d
  WHERE (d.created_at, d.row_key) < (?3, ?4) AND d.in_cloud = 1 AND d.checksum IS NULL
  AND \(isWorkCondition)
  ORDER BY d.created_at DESC, d.row_key DESC
  LIMIT ?5
  """

private let waits = """
  d.available = 1 AND d.state <> 'unreadable' AND NOT EXISTS (SELECT 1 FROM \(onServer))
  AND \(selectedForBackup) AND NOT \(unsupported)
  """

let waitingBySha1 = """
  SELECT count(*), coalesce(sum(d.in_cloud), 0) FROM device_asset d WHERE d.checksum = ?3 AND \(waits)
  """

/// Also a Live Photo whose video the server lacks, which waits for it as any upload does.
let waitingByKey = "SELECT 1 FROM device_asset d WHERE d.id = ?3 AND \(isWorkCondition)"

let findStatement = """
  SELECT \(backupItemOf("NULL")) FROM device_asset d WHERE d.id = ?1 AND d.available = 1
  """

private func selectedPhoto(_ row: Row) -> SelectedPhoto {
  let copy: ServerCopy = switch row.longOrNil(backupItemColumns) {
  case 3: .untrashed
  case 2: .locked
  case 1: .trashed
  default: .none
  }
  return SelectedPhoto(
    item: backupItem(row), copy: copy, lacksVideo: !row.isNull(2), isSupported: !row.bool(backupItemColumns + 1),
    hash: PhotoHash(rawValue: row.text(backupItemColumns + 2)) ?? .pending
  )
}

private let selectedByKey = """
  SELECT \(backupItemOf(withoutVideo)), (
    SELECT max(CASE WHEN r.deleted_at IS NOT NULL THEN 1 WHEN r.visibility = 'locked' THEN 2 ELSE 3 END) FROM \(onServer)
  ), \(unsupported), d.state
  FROM device_asset d
  WHERE d.id = ?3 AND d.available = 1 AND \(selectedForBackup)
  """

private let selectedStatement = """
  SELECT \(backupItemOf(withoutVideo)), (
    SELECT max(CASE WHEN r.deleted_at IS NOT NULL THEN 1 WHEN r.visibility = 'locked' THEN 2 ELSE 3 END) FROM \(onServer)
  ), \(unsupported), d.state
  FROM device_asset d
  WHERE (d.created_at, d.row_key) < (?3, ?4) AND d.available = 1 AND \(selectedForBackup)
  ORDER BY d.created_at DESC, d.row_key DESC
  LIMIT ?5
  """
