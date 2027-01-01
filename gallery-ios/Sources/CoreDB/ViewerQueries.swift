import CoreAPI
import CoreModel
import Foundation

/// What the viewer reads, one photo at a time.
public struct DatabaseViewerLibrary: ViewerLibrary {
  private let db: CoreDatabase

  public init(_ db: CoreDatabase) { self.db = db }

  public func row(_ key: RowKey) async throws -> ViewerRow? { try await db.read { try $0.viewerRow(key) } }

  public func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error> {
    db.observe([remoteRow + "1", deviceRow]) { try $0.viewerRow(key) }
  }

  public func facts(_ key: RowKey) async throws -> PhotoDetails? { try await db.read { try $0.photoFacts(key) } }

  public func stack(_ id: RemoteId) async throws -> [ViewerRow] {
    try await db.read { try $0.query(stackRows, id, row: ViewerRow.init(remote:)).compactMap { $0 } }
  }

  public func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId? {
    try await db.read { try $0.single(spaceOf, asset, user) { $0.id(0) } }
  }

  /// Every space of `user`'s that has the photo, by name: what its details say it appears in.
  public func spaces(with asset: RemoteId, for user: RemoteId) async throws -> [SpaceMention] {
    try await db.read { try $0.query(spacesOf, asset, user, row: { SpaceMention(id: $0.id(0), name: $0.text(1)) }) }
  }
}

extension DatabaseViewerLibrary: SelectionLibrary {
  /// In steps, so that a selection of everything holds no reader for long.
  public func rows(of keys: [RowKey]) async throws -> [ViewerRow] {
    var out: [ViewerRow] = []
    let lows = keys.filter { $0.high == 0 }.map(\.low)
    for start in stride(from: 0, to: lows.count, by: 2_000) {
      let list = lows[start..<min(start + 2_000, lows.count)].map(String.init).joined(separator: ",")
      out += try await db.read { sql in
        let remote = try sql.query(remoteRows, "[\(list)]", row: ViewerRow.init(remote:)).compactMap { $0 }
        // The server's row first: an uploaded photo keeps its number, and the server's row says more.
        return remote + (try sql.query(deviceRows, "[\(list)]", row: ViewerRow.init(device:)).compactMap { $0 })
      }
    }
    return out
  }

  public func rowChanges() -> AsyncThrowingStream<Void, any Error> { db.observe([remoteRow + "1", deviceRow]) { _ in } }
}

extension Sql {
  fileprivate func viewerRow(_ key: RowKey) throws -> ViewerRow? {
    guard key.high == 0 else { return nil }
    // The server's row first: an uploaded photo keeps its number, and the server's row says more.
    if let row = try single(remoteRow + "r.row_key = ?1", key.low, row: ViewerRow.init(remote:)) { return row }
    return try single(deviceRow, key.low, row: ViewerRow.init(device:)) ?? nil
  }

  fileprivate func photoFacts(_ key: RowKey) throws -> PhotoDetails? {
    guard key.high == 0 else { return nil }
    if let facts = try single(remoteFacts, key.low, row: PhotoDetails.init(remote:)) { return facts }
    return try single(deviceFacts, key.low) {
      var facts = PhotoDetails()
      facts.latitude = $0.realOrNil(0)
      facts.longitude = $0.realOrNil(1)
      return facts
    }
  }
}

// The device copy is the first of those with the bytes, as the timeline has it.
private let remoteRow = """
  SELECT r.row_key, r.id, d.id, r.type, r.duration_ms, r.live_photo_video_id, d.playback_style, d.in_cloud, r.width, r.height,
    r.name, r.owner_id, r.is_favorite, r.is_edited, r.deleted_at, r.visibility, r.stack_id, r.thumb_hash, r.created_at,
    r.local_date_time, r.id IS (SELECT s.primary_asset_id FROM stack s WHERE s.id = r.stack_id)
  FROM remote_asset r
  LEFT JOIN device_asset d ON d.row_key = (
    SELECT min(e.row_key) FROM device_asset e WHERE e.checksum = r.checksum AND e.available = 1
  )
  WHERE
  """ + " "

private let deviceRow = """
  SELECT row_key, id, type, duration_ms, playback_style, in_cloud, width, height, name, is_favorite, created_at
  FROM device_asset WHERE row_key = ?1
  """

private let remoteRows = remoteRow + "r.row_key IN (SELECT value FROM json_each(?1))"

private let deviceRows = """
  SELECT row_key, id, type, duration_ms, playback_style, in_cloud, width, height, name, is_favorite, created_at
  FROM device_asset WHERE row_key IN (SELECT value FROM json_each(?1))
  AND NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.row_key = device_asset.row_key)
  """

/// The cover first, then in the order they were taken. Nothing that does not show.
private let stackRows = remoteRow + """
  r.stack_id = ?1 AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')
  ORDER BY r.id <> coalesce((SELECT s.primary_asset_id FROM stack s WHERE s.id = ?1), x''), r.created_at, r.row_key
  """

private let remoteFacts = """
  SELECT e.date_time_original, e.time_zone, e.description, e.city, e.state, e.country, e.latitude, e.longitude, e.make, e.model,
    e.lens, e.exposure_time, e.f_number, e.focal_length, e.iso, e.file_size, u.name, e.rating
  FROM remote_asset r
  LEFT JOIN remote_exif e ON e.asset_id = r.id
  LEFT JOIN user u ON u.id = r.owner_id AND NOT EXISTS (SELECT 1 FROM auth_user a WHERE a.id = r.owner_id)
  WHERE r.row_key = ?1
  """

private let deviceFacts = "SELECT latitude, longitude FROM device_asset WHERE row_key = ?1"

/// What was added to a space itself comes first, as in the Flutter app, then its libraries, then albums it shows.
private let spaceOf = """
  SELECT space FROM (
    SELECT sa.space_id AS space, 1 AS path FROM shared_space_asset sa
    CROSS JOIN remote_asset r ON r.id = sa.asset_id AND r.deleted_at IS NULL
    WHERE sa.asset_id = ?1
    UNION ALL
    SELECT sl.space_id, 2 FROM remote_asset r CROSS JOIN shared_space_library sl ON sl.library_id = r.library_id
    WHERE r.id = ?1 AND r.deleted_at IS NULL
    UNION ALL
    SELECT l.space_id, 3 FROM shared_space_album_asset aa
    CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id AND l.show_in_timeline = 1
    CROSS JOIN remote_asset r ON r.id = aa.asset_id AND r.deleted_at IS NULL
    WHERE aa.asset_id = ?1
  )
  JOIN shared_space_member m ON m.space_id = space AND m.user_id = ?2
  ORDER BY path, space LIMIT 1
  """

/// Every path, as `spaceOf`, and an album linked to a space counts whether its timeline shows it or not: the photo is in the
/// space all the same.
private let spacesOf = """
  SELECT s.id, s.name FROM shared_space s
  JOIN shared_space_member m ON m.space_id = s.id AND m.user_id = ?2
  WHERE EXISTS (SELECT 1 FROM remote_asset r WHERE r.id = ?1 AND r.deleted_at IS NULL) AND (
    EXISTS (SELECT 1 FROM shared_space_asset sa WHERE sa.space_id = s.id AND sa.asset_id = ?1)
    OR EXISTS (
      SELECT 1 FROM remote_asset r CROSS JOIN shared_space_library sl ON sl.library_id = r.library_id
      WHERE r.id = ?1 AND sl.space_id = s.id
    )
    OR EXISTS (
      SELECT 1 FROM shared_space_album_asset aa CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
      WHERE aa.asset_id = ?1 AND l.space_id = s.id
    )
  )
  ORDER BY s.name COLLATE NOCASE, s.id
  """

extension ViewerRow {
  fileprivate init?(remote row: Row) {
    let device = row.textOrNil(2).map { DeviceKey($0) }
    guard let ref = AssetRef(row: RowKey(low: row.long(0)), remote: row.id(1), device: device) else { return nil }
    self.init(ref: ref, createdAt: row.long(18))
    isVideo = row.text(3) == "video"
    durationMs = row.longOrNil(4)
    motion = row.idOrNil(5)
    isAnimated = !isVideo && motion == nil && (durationMs ?? 0) > 0
    isDeviceLive = row.textOrNil(6) == PlaybackStyle.livePhoto.rawValue
    isInCloud = device != nil && row.bool(7)
    width = row.longOrNil(8).map(Int.init)
    height = row.longOrNil(9).map(Int.init)
    name = row.text(10)
    owner = row.id(11)
    isFavorite = row.bool(12)
    isEdited = row.bool(13)
    isTrashed = !row.isNull(14)
    visibility = Visibility(rawValue: row.text(15)) ?? .timeline
    stack = row.idOrNil(16)
    thumbHash = row.blobOrNil(17)
    localDateTime = row.longOrNil(19)
    isStackTop = row.bool(20)
  }

  fileprivate init?(device row: Row) {
    guard let ref = AssetRef(row: RowKey(low: row.long(0)), device: DeviceKey(row.text(1))) else { return nil }
    self.init(ref: ref, createdAt: row.long(10))
    let style = PlaybackStyle(rawValue: row.text(4)) ?? .unknown
    isVideo = row.text(2) == DeviceAssetType.video.rawValue
    durationMs = row.longOrNil(3)
    isAnimated = style == .imageAnimated
    isDeviceLive = style == .livePhoto
    isInCloud = row.bool(5)
    width = row.longOrNil(6).map(Int.init)
    height = row.longOrNil(7).map(Int.init)
    name = row.text(8)
    isFavorite = row.bool(9)
  }
}

extension PhotoDetails {
  fileprivate init(remote row: Row) {
    self.init()
    takenAt = row.longOrNil(0)
    timeZone = row.textOrNil(1)
    description = row.textOrNil(2) ?? ""
    city = row.textOrNil(3)
    state = row.textOrNil(4)
    country = row.textOrNil(5)
    latitude = row.realOrNil(6)
    longitude = row.realOrNil(7)
    make = row.textOrNil(8)
    model = row.textOrNil(9)
    lens = row.textOrNil(10)
    exposureTime = row.textOrNil(11)
    fNumber = row.realOrNil(12)
    focalLength = row.realOrNil(13)
    iso = row.longOrNil(14).map(Int.init)
    fileSize = row.longOrNil(15)
    ownerName = row.textOrNil(16)
    // Older servers said 0 for none; there are no stars below one.
    rating = row.longOrNil(17).map(Int.init).flatMap { $0 >= 1 ? $0 : nil }
  }
}
