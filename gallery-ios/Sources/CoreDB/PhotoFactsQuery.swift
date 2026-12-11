import CoreAPI
import CoreModel
import Foundation

extension Sql {
  /// What tiles of `rows` need, without those that are gone or locked. With `lockedOf`, only the locked photos of that user,
  /// marked as such and without the device copy, as the locked folder shows them (`timeline.repository.dart` `locked`).
  func photoFacts(_ rows: [RowKey], lockedOf owner: RemoteId? = nil) throws -> [RowKey: PhotoFacts] {
    let keys = "[" + rows.filter { $0.high == 0 }.map { "\($0.low)" }.joined(separator: ",") + "]"
    var found: [RowKey: PhotoFacts] = [:]
    let isLocked = owner != nil
    let server: (String, [(any Bindable)?]) = owner.map { (lockedFactsStatement, [keys, $0]) } ?? (serverFactsStatement, [keys])
    try each(server.0, server.1) { row in
      let key = RowKey(low: row.long(0))
      let device = isLocked ? nil : row.textOrNil(14).map { DeviceKey($0) }
      guard let ref = AssetRef(row: key, remote: row.id(1), device: device) else { return }
      let kind = photoKind(row.text(3)), duration = row.longOrNil(5)
      found[key] = PhotoFacts(
        ref: ref, owner: row.id(2), kind: kind, name: row.text(4), createdAt: row.long(6), width: row.longOrNil(7).map { Int($0) },
        height: row.longOrNil(8).map { Int($0) }, milliseconds: duration, isEdited: row.bool(9),
        isAnimated: kind == .image && row.isNull(10) && (duration ?? 0) > 0, isLocked: isLocked, thumbHash: row.blobOrNil(11).map { [UInt8]($0) },
        deviceVersion: device == nil ? nil : row.deviceVersion(15), inCloud: row.bool(20), stack: row.int(12), city: row.textOrNil(13)
      )
    }
    if isLocked { return found }
    try each(deviceFactsStatement, [keys]) { row in
      let key = RowKey(low: row.long(0))
      guard found[key] == nil, let ref = AssetRef(row: key, device: DeviceKey(row.text(1))) else { return }
      found[key] = PhotoFacts(
        ref: ref, kind: photoKind(row.text(2)), name: row.text(3), createdAt: row.long(6), width: row.longOrNil(7).map { Int($0) },
        height: row.longOrNil(8).map { Int($0) }, milliseconds: row.longOrNil(4), isAnimated: row.text(10) == "imageAnimated",
        deviceVersion: row.deviceVersion(5), inCloud: row.bool(11)
      )
    }
    return found
  }
}

private func photoKind(_ type: String) -> PhotoKind { type == "image" ? .image : type == "video" ? .video : .other }

extension Row {
  /// Of five columns: adjusted_at, created_at, width, height, resource_name.
  fileprivate func deviceVersion(_ first: Int32) -> Int64 {
    var sum = StableHash()
    for column in first..<first + 4 { sum.add(longOrNil(column) ?? -1) }
    sum.add(text(first + 4).utf8)
    return sum.value
  }
}

let photoFactsStatements = [serverFactsStatement, deviceFactsStatement]

/// With a file of this device that has the photo's bytes, if it can be read. Of several the one that was stored first.
private let serverFactsStatement = factsOfServer + "WHERE r.visibility <> 'locked'"

/// The owner's (?2) locked photos that are not in the trash; others are none of the folder's.
let lockedFactsStatement = factsOfServer + "WHERE r.visibility = 'locked' AND r.owner_id = ?2 AND r.deleted_at IS NULL"

private let factsOfServer = """
  SELECT r.row_key, r.id, r.owner_id, r.type, r.name, r.duration_ms, r.created_at, r.width, r.height, r.is_edited,
    r.live_photo_video_id, r.thumb_hash,
    CASE WHEN r.stack_id IS NULL THEN 0 ELSE (
      SELECT count(*) FROM remote_asset o WHERE o.stack_id = r.stack_id AND o.deleted_at IS NULL
      AND o.visibility IN ('timeline', 'archive')
    ) END,
    e.city, d.id, d.adjusted_at, d.created_at, d.width, d.height, d.resource_name, coalesce(d.in_cloud, 0)
  FROM json_each(?1) k CROSS JOIN remote_asset r ON r.row_key = k.value
  LEFT JOIN remote_exif e ON e.asset_id = r.id
  LEFT JOIN device_asset d ON d.row_key = (
    SELECT min(c.row_key) FROM device_asset c WHERE c.checksum = r.checksum AND c.available = 1
  )

  """

/// Not of a photo whose server row is locked.
private let deviceFactsStatement = """
  SELECT d.row_key, d.id, d.type, d.name, d.duration_ms, d.adjusted_at, d.created_at, d.width, d.height, d.resource_name,
    d.playback_style, d.in_cloud
  FROM json_each(?1) k CROSS JOIN device_asset d ON d.row_key = k.value
  WHERE NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.visibility = 'locked')
  """
