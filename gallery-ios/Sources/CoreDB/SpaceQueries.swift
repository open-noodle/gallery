import CoreAPI
import CoreModel
import Foundation

/// Spaces as they were synced, with what the server said of them last. Every read is one snapshot, done again when something it
/// reads changed, the server's words included.
public final class DatabaseSpaces: Sendable {
  private let db: CoreDatabase
  private let session: LiveValue<SessionState>
  private let onFailure: @Sendable (any Error) -> Void
  /// A sync commits often, and a space counts every photo of its three ways in.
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

  public func spaces() -> AsyncStream<SpacesState> {
    follow(first: .loading, signedOut: .loading, failed: .failed, spaceStatements) { account, sql in .ready(try sql.spaces(account)) }
  }

  public func space(_ id: RemoteId) -> AsyncStream<Space?> {
    // What cannot be read is not gone: the last that could stays.
    follow(first: nil, signedOut: nil, failed: nil, spaceStatements) { account, sql in try sql.spaces(account, only: id).first }
  }

  public func albums(of space: RemoteId) -> AsyncStream<[SpaceAlbumCard]> {
    follow(first: [], signedOut: [], failed: nil, [shelfStatement, holdsStatement]) { account, sql in
      guard try sql.holds(account) else { return [] }
      return try sql.query(shelfStatement, space) { row in
        SpaceAlbumCard(
          id: row.id(0), name: row.text(1), cover: row.longOrNil(5).map { RowKey(low: $0) },
          coverColor: UInt32(truncatingIfNeeded: row.long(6)) & 0xFF_FFFF, photos: row.int(4), showsInSpace: row.bool(2), linkedAt: row.long(3)
        )
      }
    }
  }

  public func rows(of space: RemoteId) async throws -> Set<RowKey> {
    try await db.read { sql in Set(try sql.query(spaceRowsStatement, space) { RowKey(low: $0.long(0)) }) }
  }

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

extension Sql {
  /// The viewer's spaces, the server's words on top. Until a whole stream has come, what only the server knows is there too.
  func spaces(_ account: AccountKey, only: RemoteId? = nil) throws -> [Space] {
    guard try holds(account) else { return [] }
    let viewer = account.userId
    let news = SpaceNews.decode(try single(newsStatement, account.userId, account.local) { $0.text(0) })
    let said = Dictionary(news.map { ($0.id, $0) }) { a, _ in a }
    var synced = try query(spacesStatement, viewer, only) { row in
      var space = Space(id: row.id(0), name: row.text(1), createdBy: row.id(4), createdAt: row.long(7), updatedAt: row.long(8))
      space.description = row.textOrNil(2) ?? ""
      space.color = SpaceColor(wire: row.textOrNil(3))
      space.hasPeople = row.bool(5)
      space.lastActivityAt = row.longOrNil(6)
      space.role = spaceRole(createdBy: space.createdBy, member: SpaceRole(wire: row.textOrNil(9)), viewer: viewer)
      space.showsInTimeline = row.isNull(10) ? true : row.bool(10)
      space.albums = row.int(11)
      return space
    }
    for i in synced.indices {
      let id = synced[i].id
      synced[i].photos = Int(try long(spacePhotoCountStatement, id))
      let cover = try single(spaceCoverStatement, id) { ($0.long(0), $0.long(1)) }
      synced[i].cover = cover.map { RowKey(low: $0.0) }
      synced[i].coverColor = UInt32(truncatingIfNeeded: cover?.1 ?? 0) & 0xFF_FFFF
      synced[i].members = orderedMembers(try query(spaceMembersStatement, id) { row in
        let user = AlbumUser(
          id: row.id(0), name: row.textOrNil(1) ?? "", email: row.textOrNil(2) ?? "", color: row.textOrNil(3) ?? "primary",
          hasPicture: row.bool(4), pictureChangedAt: row.long(5)
        )
        return SpaceMember(user, SpaceRole(wire: row.textOrNil(6)), joinedAt: row.long(7), showsInTimeline: row.bool(8))
      }, createdBy: synced[i].createdBy)
      synced[i] = synced[i].with(said[id])
    }
    let isWhole = try long(wholeStatement) == 1
    if isWhole { return synced }
    let here = Set(synced.map(\.id))
    let more = news.filter { !here.contains($0.id) && (only == nil || $0.id == only) }.map { $0.unsynced(viewer: viewer) }
    // The server lists only those the viewer is in.
    return synced + more.filter { $0.role != nil }
  }
}

/// As a space's page shows them: archived photos belong to it, locked ones are never displayed.
private let shown = "r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')"

/// Its three ways in, as `SpaceTimeline` has them.
private let reached = """
  WITH reached AS MATERIALIZED (
    SELECT r.row_key FROM shared_space_asset sa CROSS JOIN remote_asset r ON r.id = sa.asset_id WHERE sa.space_id = ?1
    UNION
    SELECT r.row_key FROM shared_space_album_link l CROSS JOIN shared_space_album_asset aa ON aa.album_id = l.album_id
    CROSS JOIN remote_asset r ON r.id = aa.asset_id WHERE l.space_id = ?1 AND l.show_in_timeline = 1
    UNION
    SELECT r.row_key FROM shared_space_library sl CROSS JOIN remote_asset r ON r.library_id = sl.library_id WHERE sl.space_id = ?1
  )
  """

private let spacePhotos = """
  FROM reached CROSS JOIN remote_asset r ON r.row_key = reached.row_key
  LEFT JOIN stack s ON s.id = r.stack_id
  WHERE \(shown) AND \(coverOrFlat)
  """

/// Every way a viewer is in a space, the creator's included, whose membership may not have arrived.
private let spacesStatement = """
  SELECT s.id, s.name, s.description, s.color, s.created_by_id, s.face_recognition_enabled, s.last_activity_at, s.created_at,
    s.updated_at, me.role, me.show_in_timeline, (SELECT count(*) FROM shared_space_album_link l WHERE l.space_id = s.id)
  FROM shared_space s LEFT JOIN shared_space_member me ON me.space_id = s.id AND me.user_id = ?1
  WHERE (me.user_id IS NOT NULL OR s.created_by_id = ?1) AND (?2 IS NULL OR s.id = ?2)
  ORDER BY s.id
  """

private let spacePhotoCountStatement = "\(reached) SELECT count(*) \(spacePhotos)"

/// The chosen one where it may be shown, or else the newest.
private let spaceCoverStatement = """
  SELECT * FROM (
    SELECT r.row_key, r.color FROM shared_space c CROSS JOIN remote_asset r ON r.id = c.thumbnail_asset_id WHERE c.id = ?1 AND \(shown)
    UNION ALL
    SELECT * FROM (\(reached) SELECT r.row_key, r.color \(spacePhotos) ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC LIMIT 1)
  ) LIMIT 1
  """

private let spaceRowsStatement = "\(reached) SELECT r.row_key \(spacePhotos)"

private let spaceMembersStatement = """
  SELECT m.user_id, u.name, u.email, u.avatar_color, u.has_profile_image, u.profile_changed_at, m.role, m.joined_at, m.show_in_timeline
  FROM shared_space_member m LEFT JOIN user u ON u.id = m.user_id WHERE m.space_id = ?1
  """

private let newsStatement = """
  SELECT c.value FROM server_cache c JOIN account a ON a.id = c.account WHERE a.user_id = ?1 AND a.local = ?2 AND c.key = '\(SpaceNews.cacheKey)'
  """

/// A whole stream has come and no reset is under way: what is not here is not there.
private let wholeStatement = "SELECT completed_at IS NOT NULL AND resetting = 0 FROM sync_state"

private let holdsStatement =
  "SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2"

private let shelfStatement = """
  SELECT a.id, a.name, l.show_in_timeline, l.created_at,
    (SELECT count(*) FROM shared_space_album_asset aa CROSS JOIN remote_asset r ON r.id = aa.asset_id WHERE aa.album_id = a.id AND \(shown)),
    k.row_key, k.color
  FROM shared_space_album_link l CROSS JOIN shared_space_album a ON a.id = l.album_id
  LEFT JOIN remote_asset k ON k.row_key = coalesce(
    (SELECT r.row_key FROM remote_asset r WHERE r.id = a.thumbnail_asset_id AND \(shown)),
    (
      SELECT r.row_key FROM shared_space_album_asset aa CROSS JOIN remote_asset r ON r.id = aa.asset_id WHERE aa.album_id = a.id AND \(shown)
      ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC LIMIT 1
    )
  )
  WHERE l.space_id = ?1
  ORDER BY l.created_at DESC, a.id
  """

private let spaceStatements = [
  spacesStatement, spacePhotoCountStatement, spaceCoverStatement, spaceMembersStatement, newsStatement, wholeStatement, holdsStatement,
]
