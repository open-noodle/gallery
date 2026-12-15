import CoreAPI
import CoreModel
import Foundation

/// A photo for the home-screen widgets, with what decides whether one may show it.
public struct WidgetPhotoRow: Hashable, Sendable {
  public let facts: PhotoFacts
  public let visibility: String
  public let isTrashed: Bool
  public let isFavorite: Bool
}

/// What the widgets' shelf is made of: random photos of the viewer's own timeline, of its favorites or of an album, and the albums
/// a widget can be set to. Locked photos have no facts here at all (`photoFacts`).
public struct DatabaseWidgetPhotos: Sendable {
  public enum Pick: Hashable, Sendable {
    case all, favorites
    case album(RemoteId)
  }

  private let db: CoreDatabase

  public init(_ db: CoreDatabase) { self.db = db }

  /// Still images in random order: the owner's own in their timeline, or what an album shows, archived ones too.
  public func random(_ pick: Pick, owner: RemoteId, count: Int) async throws -> [WidgetPhotoRow] {
    try await db.read { sql in
      let keys: [Int64] = switch pick {
      case .all: try sql.query(Self.own, owner, false, count) { $0.long(0) }
      case .favorites: try sql.query(Self.own, owner, true, count) { $0.long(0) }
      case let .album(album): try sql.query(Self.album, album, count) { $0.long(0) }
      }
      return try Self.rows(sql, keys)
    }
  }

  /// Those of `ids` there are, whatever they are now; with `album`, those still in it.
  public func rows(_ ids: [RemoteId], album: RemoteId? = nil) async throws -> [WidgetPhotoRow] {
    let list = Self.hex(ids)
    return try await db.read { sql in
      let keys: [Int64] = try sql.query(Self.byId, list, album) { $0.long(0) }
      return try Self.rows(sql, keys)
    }
  }

  /// Those of `ids` still in the Space while `viewer` is a member of it, whatever they are now.
  public func rows(_ ids: [RemoteId], space: RemoteId, viewer: RemoteId) async throws -> [WidgetPhotoRow] {
    try await db.read { sql in
      let keys: [Int64] = try sql.query(Self.inSpace, Self.hex(ids), space, viewer) { $0.long(0) }
      return try Self.rows(sql, keys)
    }
  }

  private static func hex(_ ids: [RemoteId]) -> String {
    "[" + ids.map { id in "\"" + "\(id)".filter { $0 != "-" } + "\"" }.joined(separator: ",") + "]"
  }

  /// Photos, albums, Spaces or what is in them changed: what is on the shelf may have to go. Leaving a Space, or being removed
  /// from it, is one (`specs/2026-12-15-native-widgets-design.md`, "What may be shown").
  public func changes() -> AsyncStream<Void> {
    let (changes, put) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    let observed = db.observe([Self.own, Self.album, Self.albums, Self.inSpace, Self.spacePeople] + photoFactsStatements) { _ in }
    let task = Task {
      var isFirst = true
      do {
        for try await _ in observed {
          if !isFirst { put.yield() }
          isFirst = false
        }
      } catch {}
      put.finish()
    }
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return changes
  }

  static let albums = "SELECT id, name FROM remote_album ORDER BY lower(name), id"

  public func albums() async throws -> [(id: RemoteId, name: String)] {
    try await db.read { sql in try sql.query(Self.albums) { ($0.id(0), $0.text(1)) } }
  }

  private static func rows(_ sql: Sql, _ keys: [Int64]) throws -> [WidgetPhotoRow] {
    let facts = try sql.photoFacts(keys.map { RowKey(low: $0) })
    let list = "[" + keys.map(String.init).joined(separator: ",") + "]"
    var states: [Int64: (String, Bool, Bool)] = [:]
    try sql.each(state, [list]) { states[$0.long(0)] = ($0.text(1), $0.bool(2), $0.bool(3)) }
    return keys.compactMap { key in
      guard let facts = facts[RowKey(low: key)], let (visibility, isTrashed, isFavorite) = states[key] else { return nil }
      return WidgetPhotoRow(facts: facts, visibility: visibility, isTrashed: isTrashed, isFavorite: isFavorite)
    }
  }

  static let own = """
    SELECT row_key FROM remote_asset
    WHERE owner_id = ?1 AND deleted_at IS NULL AND visibility = 'timeline' AND type = 'image' AND (?2 = 0 OR is_favorite = 1)
    ORDER BY random() LIMIT ?3
    """

  static let album = """
    SELECT r.row_key FROM remote_album_asset a CROSS JOIN remote_asset r ON r.id = a.asset_id
    WHERE a.album_id = ?1 AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive') AND r.type = 'image'
    ORDER BY random() LIMIT ?2
    """

  static let inSpace = """
    SELECT r.row_key FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    WHERE EXISTS (SELECT 1 FROM shared_space_asset a WHERE a.space_id = ?2 AND a.asset_id = r.id)
      AND EXISTS (SELECT 1 FROM shared_space_member m WHERE m.space_id = ?2 AND m.user_id = ?3)
      AND EXISTS (SELECT 1 FROM shared_space s WHERE s.id = ?2)
    """

  /// Somebody of a Space, as the widgets will show them: watched so that one hidden or gone leaves at once.
  static let spacePeople = "SELECT id, space_id, is_hidden FROM shared_space_person"

  /// Ids travel as hex: `json_each` has no blobs.
  static let byId = """
    SELECT r.row_key FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    WHERE ?2 IS NULL OR EXISTS (SELECT 1 FROM remote_album_asset a WHERE a.album_id = ?2 AND a.asset_id = r.id)
    """

  static let state = """
    SELECT r.row_key, r.visibility, r.deleted_at IS NOT NULL, r.is_favorite FROM json_each(?1) k CROSS JOIN remote_asset r
    ON r.row_key = k.value
    """
}
