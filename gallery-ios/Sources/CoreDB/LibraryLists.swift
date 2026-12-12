import CoreAPI
import CoreModel
import Foundation

/// One of the Library's own lists (20.3) for the viewer, with the rules of `timeline.repository.dart` and Android's
/// `ScopeTimelines.kt`. Nothing here shows a locked photo. Where Flutter asks for no visibility (the trash), this takes what its
/// server shows there: the timeline and the archive. Stacks lie flat, as Flutter's lists have them. Recently added and the trash
/// go by the day of their upload or trashing, on `zone`'s clock: Flutter orders them by that moment and counts them into days.
public struct LibraryListTimeline: DatabaseTimeline {
  private let list: LibraryList
  private let viewer: RemoteId
  private let zone: TimeZone

  public init(_ list: LibraryList, viewer: RemoteId, zone: TimeZone = .current) {
    self.list = list
    self.viewer = viewer
    self.zone = zone
  }

  public var statements: [String] { [Self.statement(list)] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    var out = IndexBuilder(expected: 0)
    let byMoment = list == .recentlyAdded || list == .trash
    var row = 0
    try sql.each(Self.statement(list), [viewer]) {
      if row & 0xFFF == 0 { try Task.checkCancellation() }
      row += 1
      var tile = Tile($0.long(1))
      if byMoment { tile = tile.on(day: Self.day(of: $0.long(3), zone)) }
      out.add($0.long(0), tile, more: $0.bool(2) ? TileFlags.onDevice.rawValue : 0)
    }
    return out.build(version: version)
  }

  /// The day of an instant on the clock of `zone`.
  static func day(of millis: Int64, _ zone: TimeZone) -> Int32 {
    let offset = Int64(zone.secondsFromGMT(for: Date(timeIntervalSince1970: Double(millis) / 1000))) * 1000
    let local = millis + offset
    return Int32(clamping: local >= 0 ? local / 86_400_000 : (local - 86_399_999) / 86_400_000)
  }

  static func statement(_ list: LibraryList) -> String {
    switch list {
    case .favorites: favorites
    case .videos: videos
    case .recentlyAdded: recentlyAdded
    case .recentlyTaken: recentlyTaken
    case .archive: archive
    case .trash: trash
    }
  }

  private static let columns = "r.row_key, r.tile, EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)"
  private static let order = "ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC"
  private static let shown = "r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')"
  private static let inTimeline = "r.deleted_at IS NULL AND r.visibility = 'timeline'"

  /// Favorites are the viewer's own (`AssetFavoriteV1` sets the flag of any photo the viewer sees): theirs, a partner's in the
  /// timeline, or one reached through a space, whether the space shows on the timeline or not; an album the viewer hid of a
  /// space does not lead here.
  static let favorites = """
    SELECT \(columns) FROM remote_asset r
    WHERE r.is_favorite = 1 AND \(shown)
    AND (r.owner_id = ?1 OR (r.visibility = 'timeline' AND r.owner_id IN \(MainTimeline.owners)) OR EXISTS (
      SELECT 1 FROM shared_space_asset sa JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1
      WHERE sa.asset_id = r.id
    ) OR EXISTS (
      SELECT 1 FROM shared_space_library sl JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1
      WHERE sl.library_id = r.library_id
    ) OR EXISTS (
      SELECT 1 FROM shared_space_album_asset aa
      JOIN shared_space_album_link l ON l.album_id = aa.album_id
      JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1
      WHERE aa.asset_id = r.id AND NOT EXISTS (
        SELECT 1 FROM shared_space_album_hidden h WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
      )
    ))
    \(order)
    """

  /// What the viewer's timeline could show of videos: theirs, partners', and spaces' shown on the timeline.
  static let videos = """
    SELECT \(columns) FROM remote_asset r
    WHERE r.type = 'video' AND \(inTimeline)
    AND (r.owner_id = ?1 OR r.owner_id IN \(MainTimeline.owners) OR EXISTS (
      SELECT 1 FROM shared_space_asset sa
      JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1 AND m.show_in_timeline = 1
      WHERE sa.asset_id = r.id
    ) OR EXISTS (
      SELECT 1 FROM shared_space_library sl
      JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1 AND m.show_in_timeline = 1
      WHERE sl.library_id = r.library_id
    ) OR EXISTS (
      SELECT 1 FROM shared_space_album_asset aa
      JOIN shared_space_album_link l ON l.album_id = aa.album_id AND l.show_in_timeline = 1
      JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1 AND m.show_in_timeline = 1
      WHERE aa.asset_id = r.id
    ))
    \(order)
    """

  /// The viewer's own, by upload.
  static let recentlyAdded = """
    SELECT \(columns), r.uploaded_at FROM remote_asset r
    WHERE r.uploaded_at IS NOT NULL AND \(shown) AND r.owner_id = ?1
    ORDER BY r.uploaded_at DESC, r.row_key DESC
    """

  /// The viewer's own on the timeline, by when they were taken.
  static let recentlyTaken = """
    SELECT \(columns) FROM remote_asset r
    WHERE \(inTimeline) AND r.owner_id = ?1
    \(order)
    """

  static let archive = """
    SELECT \(columns) FROM remote_asset r
    WHERE r.deleted_at IS NULL AND r.visibility = 'archive' AND r.owner_id = ?1
    \(order)
    """

  /// Last trashed first: the day it went there is the day it leaves. Trashed together, they keep the order they were taken in.
  static let trash = """
    SELECT \(columns), r.deleted_at FROM remote_asset r
    WHERE r.deleted_at IS NOT NULL AND r.visibility IN ('timeline', 'archive') AND r.owner_id = ?1
    ORDER BY r.deleted_at DESC, r.created_at DESC, r.row_key DESC
    """
}

extension Tile {
  /// The same tile on another day.
  func on(day: Int32) -> Tile { Tile(Int64(day) << 40 | packed & (1 << 40 - 1)) }
}
