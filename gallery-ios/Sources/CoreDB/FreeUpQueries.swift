import CoreAPI
import CoreModel
import Foundation

extension Sql {
  /// See `FreeUpSource`. Nil while checking.
  public func freeUp(_ session: Session, _ rules: FreeUpRules) throws -> FreeUpScan? {
    guard try isComplete(session) else { return nil }
    let albums = String(decoding: (try? JSONEncoder().encode(rules.keptAlbums.sorted())) ?? Data("[]".utf8), as: UTF8.self)
    var scan = FreeUpScan()
    try each(freeUpStatement, [session.account.userId, rules.before, rules.keepFavorites, rules.keep.rawValue, albums]) { row in
      if row.bool(6) {
        scan.notOnServer += 1
        return
      }
      if row.long(5) != 0 {
        scan.partsNotUploaded += 1
        return
      }
      scan.photos.append(FreeUpPhoto(
        device: DeviceKey(row.text(0)), row: RowKey(low: row.long(1)), name: row.text(2), createdAt: row.long(3),
        bytes: row.longOrNil(4) ?? 0
      ))
    }
    return scan
  }
}

/// The untrashed asset of the user's (?1) with the bytes of a photo, with its video if it is a Live Photo.
private func wholeOnServer(_ photo: String) -> String {
  """
  (
    SELECT min(o.row_key) FROM remote_asset o
    WHERE o.checksum = \(photo).checksum AND o.owner_id = ?1 AND o.deleted_at IS NULL AND o.library_id IS NULL AND o.mark = \(mark)
    AND (\(photo).playback_style <> 'livePhoto' OR o.live_photo_video_id IS NOT NULL)
  )
  """
}

/// The other frames of the burst `d` is the cover of; none for any other photo.
private let otherFrames = """
  device_asset f WHERE d.burst_role = \(BurstPlace.Role.cover.rawValue) AND f.burst_id = d.burst_id AND f.row_key <> d.row_key
  """

/// Here or on the server.
private func isFavorite(_ photo: String) -> String {
  """
  (\(photo).is_favorite = 1 OR EXISTS (
    SELECT 1 FROM remote_asset s
    WHERE s.checksum = \(photo).checksum AND s.owner_id = ?1 AND s.is_favorite = 1 AND s.deleted_at IS NULL
  ))
  """
}

/// Photos of this device taken at or before ?2, and with them the untrashed asset of the user's (?1) that has their bytes as last
/// hashed here, with its video if it is a Live Photo; one without such an asset is counted, not offered. Not those only in
/// iCloud, in iCloud shared albums or that cannot be read now; not favorites here or on the server while they are kept (?3), not
/// of the kind kept (?4), not in a kept album (?5, ids as JSON). Column 5 says whether parts of it are never uploaded, which
/// keeps it too, counted; column 6 whether the server lacks it. Deleting the cover of a burst deletes every frame, so what
/// keeps a frame keeps the cover.
let freeUpStatement = """
  SELECT d.id, d.row_key, d.name, d.created_at, (SELECT e.file_size FROM remote_exif e WHERE e.asset_id = r.id),
    d.other_parts <> 0 OR EXISTS (SELECT 1 FROM \(otherFrames) AND f.other_parts <> 0),
    r.row_key IS NULL OR EXISTS (SELECT 1 FROM \(otherFrames) AND (f.state <> 'hashed' OR \(wholeOnServer("f")) IS NULL))
  FROM device_asset d LEFT JOIN remote_asset r ON d.state = 'hashed' AND r.row_key = \(wholeOnServer("d"))
  WHERE d.available = 1 AND d.in_cloud = 0 AND d.is_shared = 0
  AND d.created_at <= ?2
  AND NOT (?3 AND (\(isFavorite("d")) OR EXISTS (SELECT 1 FROM \(otherFrames) AND \(isFavorite("f")))))
  AND NOT (?4 = 'photos' AND d.type = 'image') AND NOT (?4 = 'videos' AND d.type = 'video')
  AND NOT EXISTS (
    SELECT 1 FROM device_album_asset m CROSS JOIN device_album a ON a.album_key = m.album_key
    WHERE m.row_key = d.row_key AND a.id IN (SELECT value FROM json_each(?5))
  )
  ORDER BY d.created_at DESC, d.row_key DESC
  """

/// What Free up space reads, for the signed-in user.
public struct DatabaseFreeUp: FreeUpSource {
  private let db: CoreDatabase
  private let state: LiveValue<SessionState>

  public init(_ db: CoreDatabase, _ state: LiveValue<SessionState>) {
    self.db = db
    self.state = state
  }

  public func scan(_ rules: FreeUpRules) async throws -> FreeUpScan? {
    guard case let .active(session) = state.value else { return nil }
    return try await db.read { try $0.freeUp(session, rules) }
  }
}
