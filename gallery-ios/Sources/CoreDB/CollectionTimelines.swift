import CoreAPI
import CoreModel
import Foundation

/// One album, in its own order. Archived photos belong to it. Locked ones are never displayed, whatever Flutter's query lets
/// through (privacy rule), and neither is the moving part of a Live Photo.
public struct AlbumTimeline: DatabaseTimeline {
  private let viewer: RemoteId
  private let album: RemoteId

  public init(viewer: RemoteId, album: RemoteId) {
    self.viewer = viewer
    self.album = album
  }

  public var statements: [String] {
    [Self.order, Self.photos(descending: true), MainTimeline.spaces] + Self.badges
  }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    guard let order = try sql.single(Self.order, album, row: { $0.text(0) }) else {
      return IndexBuilder(expected: 0).build(version: version)
    }
    var badges = try SpaceBadges(sql, viewer)
    for paths in Self.badges { try sql.each(paths, [viewer, album]) { badges.add($0.long(0), $0.idOrNil(1)) } }
    return try read(sql, Self.photos(descending: order != "asc"), [viewer, album], version, badges)
  }

  static let order = "SELECT asset_order FROM remote_album WHERE id = ?1"

  static func photos(descending: Bool) -> String { albumPhotos("remote_album_asset", descending: descending) }

  /// Every path of the album's photos into the viewer's spaces.
  static let badges = [
    """
    SELECT r.row_key, sa.space_id FROM remote_album_asset l
    CROSS JOIN shared_space_asset sa ON sa.asset_id = l.asset_id
    CROSS JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1
    CROSS JOIN remote_asset r ON r.id = l.asset_id
    WHERE l.album_id = ?2
    """,
    """
    SELECT r.row_key, k.space_id FROM remote_album_asset l
    CROSS JOIN shared_space_album_asset aa ON aa.asset_id = l.asset_id
    CROSS JOIN shared_space_album_link k ON k.album_id = aa.album_id
    CROSS JOIN shared_space_member m ON m.space_id = k.space_id AND m.user_id = ?1
    CROSS JOIN remote_asset r ON r.id = l.asset_id
    WHERE l.album_id = ?2
    """,
    """
    SELECT r.row_key, sl.space_id FROM remote_album_asset l
    CROSS JOIN remote_asset r ON r.id = l.asset_id
    CROSS JOIN shared_space_library sl ON sl.library_id = r.library_id
    CROSS JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1
    WHERE l.album_id = ?2
    """,
  ]
}

/// An album inside a space, by its photos only: whether it shows in the space's own timeline does not matter here. Newest first,
/// as today, whatever order the album has.
public struct SpaceAlbumTimeline: DatabaseTimeline {
  private let viewer: RemoteId
  private let album: RemoteId

  public init(viewer: RemoteId, album: RemoteId) {
    self.viewer = viewer
    self.album = album
  }

  public var statements: [String] { [Self.photos] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    try read(sql, Self.photos, [viewer, album], version)
  }

  static let photos = albumPhotos("shared_space_album_asset", descending: true)
}

/// A space: what was added to it, what is in its libraries, and what is in albums it shows. A space's own tiles carry no badge.
public struct SpaceTimeline: DatabaseTimeline {
  private let space: RemoteId

  public init(space: RemoteId) { self.space = space }

  public var statements: [String] { [Self.photos] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot { try read(sql, Self.photos, [space], version) }

  static let photos = """
    WITH reached AS MATERIALIZED (
      SELECT r.row_key FROM shared_space_asset sa CROSS JOIN remote_asset r ON r.id = sa.asset_id WHERE sa.space_id = ?1
      UNION
      SELECT r.row_key FROM shared_space_album_link l CROSS JOIN shared_space_album_asset aa ON aa.album_id = l.album_id
      CROSS JOIN remote_asset r ON r.id = aa.asset_id WHERE l.space_id = ?1 AND l.show_in_timeline = 1
      UNION
      SELECT r.row_key FROM shared_space_library sl CROSS JOIN remote_asset r ON r.library_id = sl.library_id WHERE sl.space_id = ?1
    )
    SELECT r.row_key, r.tile, \(isOnDevice)
    FROM reached CROSS JOIN remote_asset r ON r.row_key = reached.row_key
    LEFT JOIN stack s ON s.id = r.stack_id
    WHERE r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')
    AND \(coverOrFlat)
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """
}

/// An album of the photo library, whatever was chosen for it. A photo the server has too is that row; two photos with the same
/// bytes are one. The device copy of a locked photo does not show.
public struct DeviceAlbumTimeline: DatabaseTimeline {
  private let viewer: RemoteId
  private let album: String

  /// `viewer` is nil before anyone signed in.
  public init(viewer: RemoteId?, album: String) {
    self.viewer = viewer ?? MainTimeline.nobody
    self.album = album
  }

  public var statements: [String] { [Self.kind, Self.photos, Self.library] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    var out = IndexBuilder(expected: 0)
    guard let (key, kind) = try sql.single(Self.kind, album, row: { ($0.long(0), $0.text(1)) }) else {
      return out.build(version: version)
    }
    var seen = RowSet()
    try sql.each(kind == "library" ? Self.library : Self.photos, kind == "library" ? [viewer] : [viewer, key]) {
      let server = $0.longOrNil(2)
      let bytes = server ?? $0.longOrNil(3) ?? $0.long(0)
      if seen.contains(bytes) { return }
      seen.insert(bytes)
      out.add(server ?? $0.long(0), Tile($0.long(1)), more: server == nil ? 0 : TileFlags.onServer.rawValue)
    }
    return out.build(version: version)
  }

  static let kind = "SELECT album_key, kind FROM device_album WHERE id = ?1"

  private static let columns = """
    SELECT d.row_key, d.tile, (
      SELECT min(r.row_key) FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.deleted_at IS NULL
    ), (SELECT min(e.row_key) FROM device_asset e WHERE e.checksum = d.checksum)
    """

  private static let rest = """
    \(isShownByPhotos("d")) AND NOT EXISTS (
      SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.visibility = 'locked'
    )
    ORDER BY d.group_day DESC, d.created_at DESC, d.row_key DESC
    """

  static let photos = """
    \(columns)
    FROM device_album_asset m CROSS JOIN device_asset d ON d.row_key = m.row_key
    WHERE m.album_key = ?2 AND \(rest)
    """

  static let library = """
    \(columns)
    FROM device_asset d
    WHERE d.is_shared = 0 AND \(rest)
    """
}

/// A photo of the server is on the device if some device photo has its bytes, in whatever album.
let isOnDevice = "EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)"

/// The photos of an album (?2), one per stack of the viewer's (?1) own, as `album_stack_collapse.dart`: of the stack's photos in
/// this album its cover, else the oldest. Other people's stacks stay flat.
private func albumPhotos(_ links: String, descending: Bool) -> String {
  let order = descending ? "DESC" : "ASC"
  return """
    SELECT r.row_key, r.tile, \(isOnDevice)
    FROM \(links) l CROSS JOIN remote_asset r ON r.id = l.asset_id
    LEFT JOIN stack s ON s.id = r.stack_id AND s.owner_id = ?1
    WHERE l.album_id = ?2 AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')
    AND (s.id IS NULL OR NOT EXISTS (
      SELECT 1 FROM remote_asset ahead
      WHERE ahead.stack_id = s.id AND ahead.id <> r.id
      AND ahead.deleted_at IS NULL AND ahead.visibility IN ('timeline', 'archive')
      AND EXISTS (SELECT 1 FROM \(links) k WHERE k.album_id = ?2 AND k.asset_id = ahead.id)
      AND (
        ahead.id = s.primary_asset_id
        OR r.id <> s.primary_asset_id AND (ahead.created_at, ahead.id) < (r.created_at, r.id)
      )
    ))
    ORDER BY r.group_day \(order), r.created_at \(order), r.row_key \(order)
    """
}

func read(
  _ sql: Sql, _ statement: String, _ args: [(any Bindable)?], _ version: Int64, _ badges: SpaceBadges = SpaceBadges()
) throws -> IndexSnapshot {
  var out = IndexBuilder(expected: 0)
  try sql.each(statement, args) {
    let key = $0.long(0)
    out.add(key, Tile($0.long(1)), more: ($0.bool(2) ? TileFlags.onDevice.rawValue : 0) | badges.flags(key))
  }
  return out.build(version: version)
}
