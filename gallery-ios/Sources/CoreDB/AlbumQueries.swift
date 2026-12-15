import CoreAPI
import CoreModel
import Foundation

/// Albums as they were synced. Every read is one snapshot, and is done again when something it reads changed.
public final class DatabaseAlbums: Sendable {
  private let db: CoreDatabase
  private let session: LiveValue<SessionState>
  private let onFailure: @Sendable (any Error) -> Void
  /// A sync commits often, and the list counts every photo in an album.
  private let pause: Duration

  /// `onFailure` is for the log.
  public init(
    _ db: CoreDatabase, session: LiveValue<SessionState>, pause: Duration = .milliseconds(300),
    onFailure: @escaping @Sendable (any Error) -> Void = { _ in }
  ) {
    self.db = db
    self.session = session
    self.pause = pause
    self.onFailure = onFailure
  }

  public func albums() -> AsyncStream<AlbumsState> {
    follow(first: .loading, signedOut: .loading, failed: .failed, albumStatements) { account, sql in .ready(try sql.albums(account)) }
  }

  public func album(_ id: RemoteId) -> AsyncStream<AlbumDetails?> {
    // What cannot be read is not gone: the last that could stays.
    follow(first: nil, signedOut: nil, failed: nil, albumStatements + [albumMembersStatement]) { account, sql in
      try sql.albums(account, only: id).first.map { AlbumDetails($0, members: try sql.albumMembers(id)) }
    }
  }

  public func rows(of album: RemoteId) async throws -> Set<RowKey> {
    try await db.read { sql in Set(try sql.query(albumRowsStatement, album) { RowKey(low: $0.long(0)) }) }
  }

  public func albums(with asset: RemoteId) async throws -> [Album] {
    guard let account else { return [] }
    return try await db.read { sql in
      try sql.query("SELECT album_id FROM remote_album_asset WHERE asset_id = ?1", asset) { $0.id(0) }
        .flatMap { try sql.albums(account, only: $0) }
        .sorted { utf16Order($0.name.lowercased(), $1.name.lowercased()) < 0 }
    }
  }

  public func users() async throws -> [AlbumUser] {
    guard let account else { return [] }
    return try await db.read { sql in
      guard try sql.holds(account) else { return [] }
      return try sql.query("SELECT \(userColumns) FROM user u WHERE u.id <> ?1", account.userId) { $0.user(0) }.sorted(by: byName)
    }
  }

  public func refs(_ rows: [RowKey]) async throws -> [AssetRef] {
    if rows.isEmpty { return [] }
    let facts = try await db.read { try $0.photoFacts(rows) }
    return rows.compactMap { facts[$0]?.ref }
  }

  private var account: AccountKey? { session.value.account }

  /// `first` goes ahead of an account's first answer, so that what another one had is not taken for it.
  private func follow<T: Sendable & Equatable>(
    first: T?, signedOut: T, failed: T?, _ statements: [String], _ query: @escaping @Sendable (AccountKey, Sql) throws -> T
  ) -> AsyncStream<T> {
    let (stream, put) = AsyncStream.makeStream(of: T.self, bufferingPolicy: .bufferingNewest(1))
    let task = Task { [db, session, pause, onFailure] in
      await followAccounts(session) { account in
        guard let account else {
          put.yield(signedOut)
          return
        }
        if let first { put.yield(first) }
        while !Task.isCancelled {
          do {
            var last: T?
            for try await now in db.observe(statements, { try query(account, $0) }) {
              if now != last { put.yield(now) }
              last = now
              try await Task.sleep(for: pause)
            }
          } catch {
            if Task.isCancelled { return }
            onFailure(error)
            if let failed { put.yield(failed) }
            try? await Task.sleep(for: .seconds(5))
          }
        }
      }
      put.finish()
    }
    // Not in here, where whoever cancelled the reader holds a lock.
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return stream
  }
}

extension SessionState {
  fileprivate var account: AccountKey? {
    switch self {
    case let .active(session): session.account
    case let .expired(account): account
    case .signedOut: nil
    }
  }
}

private func byName(_ a: AlbumUser, _ b: AlbumUser) -> Bool {
  let order = utf16Order(a.name.lowercased(), b.name.lowercased())
  return order != 0 ? order < 0 : utf16Order("\(a.id)", "\(b.id)") < 0
}

extension Row {
  /// Of the six columns of `userColumns`.
  fileprivate func user(_ first: Int32) -> AlbumUser {
    AlbumUser(
      id: id(first), name: text(first + 1), email: text(first + 2), color: text(first + 3), hasPicture: bool(first + 4),
      pictureChangedAt: long(first + 5)
    )
  }
}

extension Sql {
  /// Whether the remote tables are `account`'s.
  func holds(_ account: AccountKey) throws -> Bool { try long(holdsStatement, account.userId, account.local) == 1 }

  func albums(_ account: AccountKey, only: RemoteId? = nil) throws -> [Album] {
    guard try holds(account) else { return [] }
    return try query(albumsStatement, account.userId, only) { row in
      var album = Album(id: row.id(0), name: row.text(1), createdAt: row.long(3), updatedAt: row.long(4))
      album.description = row.text(2)
      album.isActivityEnabled = row.bool(5)
      album.order = AlbumOrder(rawValue: row.text(6)) ?? .newestFirst
      album.owner = row.isNull(7) ? nil : row.user(7)
      album.role = row.idOrNil(13) == account.userId ? .owner : AlbumRole(wire: row.textOrNil(14))
      album.isShared = row.bool(15)
      album.photos = row.int(16)
      album.firstAt = row.longOrNil(17)
      album.lastAt = row.longOrNil(18)
      album.cover = row.longOrNil(19).map { RowKey(low: $0) }
      album.isPinned = row.bool(20)
      album.coverColor = UInt32(truncatingIfNeeded: row.long(21)) & 0xFF_FFFF
      return album
    }
  }

  func albumMembers(_ album: RemoteId) throws -> [AlbumMember] {
    try query(albumMembersStatement, album) { AlbumMember($0.user(0), AlbumRole(wire: $0.textOrNil(6))) }.sorted { a, b in
      if (a.role == .owner) != (b.role == .owner) { return a.role == .owner }
      return byName(a.user, b.user)
    }
  }
}

private let holdsStatement =
  "SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2"

private let userColumns = "u.id, u.name, u.email, u.avatar_color, u.has_profile_image, u.profile_changed_at"

/// As an album's page: archived photos belong to it, locked ones are never displayed.
private let shown = "r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')"

/// The chosen cover where it may be shown, or else the newest photo.
private let cover = """
  coalesce(
    (SELECT r.row_key FROM remote_asset r WHERE r.id = a.thumbnail_asset_id AND \(shown)),
    (
      SELECT r.row_key FROM remote_album_asset m CROSS JOIN remote_asset r ON r.id = m.asset_id WHERE m.album_id = a.id AND \(shown)
      ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC LIMIT 1
    )
  )
  """

// One that nobody is known to own is shown all the same: its rows have just not all arrived.
private let albumsStatement = """
  SELECT c.*, (SELECT k.color FROM remote_asset k WHERE k.row_key = c.cover) FROM (
    SELECT a.id, a.name, a.description, a.created_at, a.updated_at, a.is_activity_enabled, a.asset_order, \(userColumns), o.user_id,
      me.role, EXISTS (SELECT 1 FROM remote_album_user other WHERE other.album_id = a.id AND other.role <> 'owner'),
      coalesce(p.n, 0), p.first, p.last, \(cover) AS cover, a.is_pinned
    FROM remote_album a
    LEFT JOIN remote_album_user o ON o.album_id = a.id AND o.user_id = (
      SELECT user_id FROM remote_album_user one WHERE one.album_id = a.id AND one.role = 'owner'
      ORDER BY user_id = ?1 DESC, user_id LIMIT 1
    )
    LEFT JOIN user u ON u.id = o.user_id
    LEFT JOIN remote_album_user me ON me.album_id = a.id AND me.user_id = ?1
    LEFT JOIN (
      SELECT l.album_id, count(*) AS n, min(r.local_date_time) AS first, max(r.local_date_time) AS last
      FROM remote_album_asset l CROSS JOIN remote_asset r ON r.id = l.asset_id
      WHERE \(shown) AND (?2 IS NULL OR l.album_id = ?2) GROUP BY l.album_id
    ) p ON p.album_id = a.id
    WHERE ?2 IS NULL OR a.id = ?2
    ORDER BY a.updated_at DESC, a.id
  ) c
  """

private let albumMembersStatement =
  "SELECT \(userColumns), m.role FROM remote_album_user m JOIN user u ON u.id = m.user_id WHERE m.album_id = ?1"

/// Also as an album of a space, which its members may see without being the album's.
private let albumRowsStatement = """
  SELECT r.row_key FROM remote_album_asset l CROSS JOIN remote_asset r ON r.id = l.asset_id WHERE l.album_id = ?1
  UNION
  SELECT r.row_key FROM shared_space_album_asset l CROSS JOIN remote_asset r ON r.id = l.asset_id WHERE l.album_id = ?1
  """

private let albumStatements = [albumsStatement, holdsStatement]
