import CoreAPI
import CoreModel
import Foundation

// The albums of a space and their folders, as they were synced.

extension DatabaseSpaces {
  /// Every album linked to a space with its folders, read again when anything they show changes. Nil where it cannot be read.
  public func albumsAndFolders(of space: RemoteId) -> AsyncStream<SpaceAlbumsState> {
    follow(first: .loading, signedOut: .loading, failed: .failed, spaceAlbumStatements) { account, sql in
      guard try sql.holds(account) else { return .ready(SpaceAlbumsContent()) }
      return .ready(try sql.spaceAlbums(space, viewer: account.userId))
    }
  }

  /// The albums linked to a space, which the link picker leaves out.
  public func linked(into space: RemoteId) async throws -> Set<RemoteId> {
    try await db.read { sql in Set(try sql.query("SELECT album_id FROM shared_space_album_link WHERE space_id = ?1", space) { $0.id(0) }) }
  }
}

extension Sql {
  func spaceAlbums(_ space: RemoteId, viewer: RemoteId) throws -> SpaceAlbumsContent {
    let day: Int64 = 86_400_000
    func floor(_ ms: Int64?) -> Int64? { ms.map { ($0 >= 0 ? $0 / day : ($0 - day + 1) / day) * day } }
    let albums = try query(spaceAlbumsStatement, space, viewer) { row in
      var album = SpaceAlbum(id: row.id(0), name: row.text(1))
      album.description = row.textOrNil(2) ?? ""
      album.showsInSpace = row.bool(3)
      album.folder = row.idOrNil(4)
      album.linkedAt = row.long(5)
      album.createdAt = row.long(6)
      album.updatedAt = row.long(7)
      album.photos = row.int(8)
      // As the server sorts: on the day, not the time (`space_album.repository.dart`).
      album.firstDay = floor(row.longOrNil(9))
      album.lastDay = floor(row.longOrNil(10))
      album.cover = row.longOrNil(11).map { RowKey(low: $0) }
      album.coverColor = UInt32(truncatingIfNeeded: row.longOrNil(12) ?? 0) & 0xFF_FFFF
      album.role = AlbumRole(wire: row.textOrNil(13))
      album.isHiddenFromMyTimeline = row.bool(14)
      return album
    }
    let folders = try query(spaceFoldersStatement, space) { SpaceAlbumFolder(id: $0.id(0), name: $0.text(1), parent: $0.idOrNil(2)) }
    return SpaceAlbumsContent(albums: albums, folders: folders)
  }
}

/// As an album's page: archived photos belong to it, locked ones are never displayed.
private let shown = "r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')"

private let spaceAlbumsStatement = """
  SELECT a.id, a.name, a.description, l.show_in_timeline, l.folder_id, l.created_at, a.created_at, a.updated_at, coalesce(p.n, 0),
    p.first, p.last, k.row_key, k.color, me.role,
    EXISTS (SELECT 1 FROM shared_space_album_hidden h WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?2)
  FROM shared_space_album_link l CROSS JOIN shared_space_album a ON a.id = l.album_id
  LEFT JOIN (
    SELECT aa.album_id, count(*) AS n, min(r.local_date_time) AS first, max(r.local_date_time) AS last
    FROM shared_space_album_link sl CROSS JOIN shared_space_album_asset aa ON aa.album_id = sl.album_id
    CROSS JOIN remote_asset r ON r.id = aa.asset_id
    WHERE sl.space_id = ?1 AND \(shown) GROUP BY aa.album_id
  ) p ON p.album_id = a.id
  LEFT JOIN remote_asset k ON k.row_key = coalesce(
    (SELECT r.row_key FROM remote_asset r WHERE r.id = a.thumbnail_asset_id AND \(shown)),
    (
      SELECT r.row_key FROM shared_space_album_asset aa CROSS JOIN remote_asset r ON r.id = aa.asset_id WHERE aa.album_id = a.id AND \(shown)
      ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC LIMIT 1
    )
  )
  LEFT JOIN remote_album_user me ON me.album_id = a.id AND me.user_id = ?2
  WHERE l.space_id = ?1
  ORDER BY a.id
  """

private let spaceFoldersStatement = "SELECT id, name, parent_id FROM shared_space_album_folder WHERE space_id = ?1 ORDER BY id"

private let holdsStatement =
  "SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2"

private let spaceAlbumStatements = [spaceAlbumsStatement, spaceFoldersStatement, holdsStatement]
