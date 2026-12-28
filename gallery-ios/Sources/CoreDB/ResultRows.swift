import CoreAPI
import CoreModel
import Foundation

/// Search results that are here: their own rows, with the tiles the timeline gives them.
extension DatabaseTimelines: LocalResultRows {
  public func tiles(of assets: [RemoteId]) async throws -> [RemoteId: LocalTile] {
    if assets.isEmpty { return [:] }
    let viewer: RemoteId? = switch session.value {
    case let .active(session): session.account.userId
    case let .expired(account): account.userId
    case .signedOut: nil
    }
    var found: [RemoteId: LocalTile] = [:]
    for start in stride(from: 0, to: assets.count, by: 2_000) {
      let list = hexList(assets[start..<min(start + 2_000, assets.count)])
      found.merge(try await db.read { sql in
        var found: [RemoteId: LocalTile] = [:]
        var spaces: [Int64: (count: Int, color: SpaceColor?)] = [:]
        if let viewer {
          try sql.each(resultSpaces, [list, viewer]) {
            let row = $0.long(0), color = SpaceColor(wire: $0.textOrNil(1))
            let now = spaces[row].map { (count: $0.count + 1, color: $0.color) } ?? (1, color)
            spaces[row] = now
          }
        }
        try sql.each(resultTiles, [list]) {
          let row = $0.long(1), tile = Tile($0.long(2))
          var flags = TileFlags(rawValue: tile.flags)
          if $0.bool(4) { flags.insert(.onDevice) }
          if let held = spaces[row] { flags.formUnion(TileFlags(spaces: held.count, color: held.color)) }
          found[$0.id(0)] = LocalTile(key: RowKey(low: row), color: tile.color, flags: flags, shape: Shape.of($0.long(3)))
        }
        return found
      }) { a, _ in a }
    }
    return found
  }
}

extension DatabaseTimelines {
  /// The colours of the viewer's spaces this device knows, for the badges of results it has no row of (B15).
  public func spaceColors() async throws -> [RemoteId: SpaceColor] {
    let viewer: RemoteId? = switch session.value {
    case let .active(session): session.account.userId
    case let .expired(account): account.userId
    case .signedOut: nil
    }
    guard let viewer else { return [:] }
    return try await db.read { sql in
      var found: [RemoteId: SpaceColor] = [:]
      try sql.each(MainTimeline.spaces, [viewer]) { if let color = SpaceColor(wire: $0.textOrNil(1)) { found[$0.id(0)] = color } }
      return found
    }
  }
}

/// The ids as one argument, for `unhex(value)` of `json_each`.
func hexList(_ ids: some Sequence<RemoteId>) -> String {
  "[" + ids.map { "\"" + "\($0)".filter { $0 != "-" } + "\"" }.joined(separator: ",") + "]"
}

/// Never a locked or deleted photo, nor the moving part of a Live Photo. A device file with the same bytes is the device copy.
private let resultTiles = """
  SELECT r.id, r.row_key, r.tile, r.shape,
    EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)
  FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
  WHERE r.visibility <> 'locked' AND r.visibility <> 'hidden' AND r.deleted_at IS NULL
  """

/// The viewer's (?2) spaces each photo is in, by any path, once each.
private let resultSpaces = """
  SELECT p.row_key, s.color FROM (
    SELECT r.row_key, sa.space_id FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    CROSS JOIN shared_space_asset sa INDEXED BY shared_space_asset_asset ON sa.asset_id = r.id
    UNION
    SELECT r.row_key, l.space_id FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    CROSS JOIN shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset ON aa.asset_id = r.id
    CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
    UNION
    SELECT r.row_key, sl.space_id FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    CROSS JOIN shared_space_library sl ON sl.library_id = r.library_id
  ) p
  CROSS JOIN shared_space s ON s.id = p.space_id
  CROSS JOIN shared_space_member m ON m.space_id = s.id AND m.user_id = ?2
  ORDER BY p.row_key, s.id
  """
