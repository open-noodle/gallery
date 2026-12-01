import CoreAPI
import CoreModel
import Foundation

// Writes to the device tables. What to scan, when to hash and what may be dropped is slice 7's.

/// `library` is Recents, which holds every photo that is not shared; `shared` an iCloud shared album.
public enum DeviceAlbumKind: String, CaseIterable, Sendable { case library, user, smart, shared }

public enum DeviceAssetType: String, Sendable { case image, video }

public enum PlaybackStyle: String, CaseIterable, Sendable { case unknown, image, video, imageAnimated, livePhoto, videoLooping }

/// Parts of a photo that are never uploaded.
public struct OtherParts: OptionSet, Sendable {
  public let rawValue: Int
  public init(rawValue: Int) { self.rawValue = rawValue }
  /// The unedited original behind an edit.
  public static let original = OtherParts(rawValue: 1)
  /// The RAW beside a JPEG.
  public static let raw = OtherParts(rawValue: 2)
}

/// A photo of the library, as a scan sees it.
public struct DeviceAssetRow: Equatable, Sendable {
  public var key: DeviceKey
  /// What it uploads with.
  public var name: String
  /// Lower case with the dot; empty for none.
  public var `extension`: String
  public var type: DeviceAssetType
  public var playbackStyle: PlaybackStyle
  public var isShared: Bool
  public var version: DeviceVersion
  public var modifiedAt: Int64?
  public var durationMs: Int64?
  public var isFavorite = false
  public var latitude: Double?
  public var longitude: Double?
  public var otherParts: OtherParts = []

  public init(
    key: DeviceKey, name: String, extension: String, type: DeviceAssetType, playbackStyle: PlaybackStyle, isShared: Bool,
    version: DeviceVersion
  ) {
    self.key = key
    self.name = name
    self.extension = `extension`
    self.type = type
    self.playbackStyle = playbackStyle
    self.isShared = isShared
    self.version = version
  }

  fileprivate init(_ row: Row) {
    self.init(
      key: DeviceKey(row.text(1)), name: row.text(2), extension: row.text(3),
      type: DeviceAssetType(rawValue: row.text(4)) ?? .image,
      playbackStyle: PlaybackStyle(rawValue: row.text(5)) ?? .unknown, isShared: row.bool(6),
      version: DeviceVersion(
        adjustedAt: row.longOrNil(7), createdAt: row.long(8), width: row.longOrNil(9).map(Int.init),
        height: row.longOrNil(10).map(Int.init), resourceName: row.text(11)
      )
    )
    modifiedAt = row.longOrNil(12)
    durationMs = row.longOrNil(13)
    isFavorite = row.bool(14)
    latitude = row.realOrNil(15)
    longitude = row.realOrNil(16)
    otherParts = OtherParts(rawValue: row.int(17))
  }

  /// In the order of `deviceColumns`.
  fileprivate var bound: [(any Bindable)?] {
    [
      key.localIdentifier, name, self.extension, type.rawValue, playbackStyle.rawValue, isShared, version.adjustedAt,
      version.createdAt, version.width, version.height, version.resourceName, modifiedAt, durationMs, isFavorite, latitude,
      longitude, otherParts.rawValue,
    ]
  }
}

private let deviceColumns = [
  "id", "name", "extension", "type", "playback_style", "is_shared", "adjusted_at", "created_at", "width", "height",
  "resource_name", "modified_at", "duration_ms", "is_favorite", "latitude", "longitude", "other_parts",
]

private let storedDevice =
  "SELECT row_key, \(deviceColumns.joined(separator: ", ")), group_day, available FROM device_asset WHERE id = ?1"

private let insertDevice =
  "INSERT INTO device_asset (\(deviceColumns.joined(separator: ", ")), row_key, group_day, state, color) VALUES ("
  + (1...deviceColumns.count + 2).map { "?\($0)" }.joined(separator: ", ") + ", 'pending', 0)"

private let updateDevice = "UPDATE device_asset SET "
  + deviceColumns.enumerated().map { "\($1) = ?\($0 + 1)" }.joined(separator: ", ")
  + ", group_day = ?\(deviceColumns.count + 1), available = 1 WHERE row_key = ?\(deviceColumns.count + 2)"

private let sameVersion =
  "row_key = ?1 AND adjusted_at IS ?2 AND created_at = ?3 AND width IS ?4 AND height IS ?5 AND resource_name = ?6"

extension Transaction {
  // Albums

  /// Stores or updates an album and returns its key.
  @discardableResult
  public func putDeviceAlbum(id: String, name: String, kind: DeviceAlbumKind, updatedAt: Int64? = nil) throws -> Int64 {
    // An upsert would write the row again, and whoever watches albums would read them again after every scan.
    let known = try single(
      "SELECT album_key, name, kind, updated_at FROM device_album WHERE id = ?1", id,
      row: { (key: $0.long(0), same: $0.text(1) == name && $0.text(2) == kind.rawValue && $0.longOrNil(3) == updatedAt) }
    )
    if let known, known.same { return known.key }
    if let known {
      try execute(
        "UPDATE device_album SET name = ?2, kind = ?3, updated_at = ?4 WHERE album_key = ?1", known.key, name, kind.rawValue,
        updatedAt
      )
      return known.key
    }
    return try long(
      "INSERT INTO device_album (id, name, kind, updated_at) VALUES (?1, ?2, ?3, ?4) RETURNING album_key", id, name,
      kind.rawValue, updatedAt
    )
  }

  /// Its photos stay. So does what was chosen for it.
  public func deleteDeviceAlbum(id: String) throws { try execute("DELETE FROM device_album WHERE id = ?1", id) }

  /// The albums a photo is in, as a whole. Recents is never among them.
  public func setAlbums(of row: Int64, to albums: Set<Int64>) throws {
    let before = Set(try query("SELECT album_key FROM device_album_asset WHERE row_key = ?1", row) { $0.long(0) })
    for album in before.subtracting(albums) {
      try execute("DELETE FROM device_album_asset WHERE album_key = ?1 AND row_key = ?2", album, row)
    }
    for album in albums.subtracting(before) { try execute("INSERT INTO device_album_asset VALUES (?1, ?2)", album, row) }
  }

  /// The photos an album holds, as a whole.
  public func setPhotos(ofAlbum album: Int64, to rows: Set<Int64>) throws {
    let before = Set(try query("SELECT row_key FROM device_album_asset WHERE album_key = ?1", album) { $0.long(0) })
    for row in before.subtracting(rows) {
      try execute("DELETE FROM device_album_asset WHERE album_key = ?1 AND row_key = ?2", album, row)
    }
    for row in rows.subtracting(before) { try execute("INSERT INTO device_album_asset VALUES (?1, ?2)", album, row) }
  }

  public func chooseAlbum(_ account: AccountKey, _ album: String, _ selection: AlbumSelection) throws {
    try execute(
      "INSERT INTO device_album_choice VALUES (?1, ?2, ?3) "
        + "ON CONFLICT (account, album_id) DO UPDATE SET selection = excluded.selection WHERE selection <> excluded.selection",
      accountId(account), album, selection.rawValue
    )
  }

  public func linkAlbum(_ account: AccountKey, _ album: String, to remoteAlbum: RemoteId) throws {
    try execute(
      "INSERT INTO device_album_link VALUES (?1, ?2, ?3, 0) "
        + "ON CONFLICT (account, album_id) DO UPDATE SET remote_album_id = excluded.remote_album_id, seen = 0",
      accountId(account), album, remoteAlbum
    )
  }

  // Photos

  /// Stores what a scan saw and returns the row key. Another version loses its checksum, which becomes the previous one, and is
  /// hashed again. Where only the modification date moved the checksum stays, because a favorite moves it too.
  @discardableResult
  public func putDeviceAsset(_ asset: DeviceAssetRow, zone: TimeZone) throws -> Int64 {
    let day = localDay(asset.version.createdAt, zone)
    let stored = try single(storedDevice, asset.key.localIdentifier) {
      (row: $0.long(0), asset: DeviceAssetRow($0), day: $0.long(18), available: $0.bool(19))
    }
    guard let stored else {
      let row = try reserveRowKeys(1)
      try execute(insertDevice, asset.bound + [row, day])
      return row
    }
    if stored.asset == asset, stored.day == day, stored.available { return stored.row }
    let row = stored.asset.version == asset.version ? stored.row : try newBytes(stored.row)
    try run(updateDevice, asset.bound + [day, row])
    let inPlace = stored.asset.version.createdAt == asset.version.createdAt && stored.day == day
      && stored.asset.isShared == asset.isShared && stored.available
    if inPlace { retile(row) } else { rearranged() }
    return row
  }

  /// Kept, with its checksum and its place: access to it was lost, or it is not among the photos the user picked.
  public func markUnavailable(_ row: Int64) throws {
    try run("UPDATE device_asset SET available = 0 WHERE row_key = ?1 AND available = 1", row)
  }

  public func deleteDeviceAsset(_ row: Int64) throws { try execute("DELETE FROM device_asset WHERE row_key = ?1", row) }

  /// Whether the bytes are only in iCloud, which changes nothing on screen.
  public func setInCloud(_ row: Int64, _ inCloud: Bool) throws {
    try run("UPDATE device_asset SET in_cloud = ?2 WHERE row_key = ?1 AND in_cloud <> ?2", row, inCloud)
  }

  public func setCloudId(_ row: Int64, _ cloudId: String?) throws {
    try run("UPDATE device_asset SET cloud_id = ?2 WHERE row_key = ?1 AND cloud_id IS NOT ?2", row, cloudId)
  }

  /// Takes the checksum of the server's row for the same iCloud photo, edit, instant and place, where none is known, and
  /// returns how many did. The app has always sent whole seconds, so that is what is compared.
  @discardableResult
  public func inheritChecksums() throws -> Int {
    let before = sql.totalChanges
    try execute("""
      UPDATE device_asset SET checksum = r.checksum, state = 'hashed', inherited = 1
      FROM remote_asset_cloud_id c CROSS JOIN remote_asset r ON r.id = c.asset_id
      WHERE c.cloud_id = device_asset.cloud_id AND device_asset.checksum IS NULL
      AND c.adjustment_time / 1000 IS device_asset.adjusted_at / 1000 AND c.created_at / 1000 IS device_asset.created_at / 1000
      AND c.latitude IS device_asset.latitude AND c.longitude IS device_asset.longitude
      """)
    let inherited = Int(sql.totalChanges - before)
    if inherited > 0 {
      try execute("DELETE FROM device_hash_failure WHERE row_key IN (SELECT row_key FROM device_asset WHERE inherited = 1)")
    }
    return inherited
  }

  /// The hash of one version, read from its bytes; `paired` is the video's, of a Live Photo. Ignored, with false, when the
  /// photo has changed since it was read, or is gone. Other bytes than known keep the old checksum as the previous one.
  @discardableResult
  public func setChecksum(_ row: Int64, _ version: DeviceVersion, sha1: Data, paired: Data? = nil) throws -> Bool {
    let stored = try single(
      "SELECT checksum FROM device_asset WHERE \(sameVersion)", row, version.adjustedAt, version.createdAt, version.width,
      version.height, version.resourceName
    ) { $0.blobOrNil(0) }
    guard let checksum = stored else { return false }
    try run("DELETE FROM device_hash_failure WHERE row_key = ?1", row)
    if checksum == sha1 {
      // What was known holds, now from the bytes. No photo changes.
      try run(
        "UPDATE device_asset SET inherited = 0, paired_checksum = ?2 "
          + "WHERE row_key = ?1 AND (inherited = 1 OR paired_checksum IS NOT ?2)",
        row, paired
      )
      return true
    }
    let now = checksum == nil ? row : try newBytes(row)
    let store = "UPDATE device_asset SET checksum = ?2, paired_checksum = ?3, state = 'hashed' WHERE row_key = ?1"
    try execute(store, now, sha1, paired)
    return true
  }

  /// The server has the bytes `sha1` of the photo at `row`.
  public func rememberUploaded(_ row: Int64, sha1: Data) throws {
    try run("UPDATE device_asset SET previous_checksum = ?2 WHERE row_key = ?1 AND previous_checksum IS NOT ?2", row, sha1)
  }

  /// The photo at `row` has other bytes now, and nothing is known of them. Returns its row key. The previous checksum is what the
  /// server may hold: an edit of an edit that was never uploaded does not replace it.
  private func newBytes(_ row: Int64) throws -> Int64 {
    try execute("""
      UPDATE device_asset SET previous_checksum = CASE
        WHEN EXISTS (
          SELECT 1 FROM remote_asset r WHERE r.checksum = device_asset.checksum
          AND r.owner_id = (SELECT a.user_id FROM sync_state s JOIN account a ON a.id = s.account)
        ) THEN checksum
        ELSE coalesce(previous_checksum, checksum)
      END, checksum = NULL, paired_checksum = NULL, inherited = 0, in_cloud = 0, state = 'pending', color = 0
      WHERE row_key = ?1
      """, row)
    try execute("DELETE FROM device_hash_failure WHERE row_key = ?1", row)
    // A server photo that continued it keeps the key; the photo on the device becomes another.
    if try long("SELECT count(*) FROM remote_asset WHERE row_key = ?1", row) == 0 { return row }
    let fresh = try reserveRowKeys(1)
    try execute("UPDATE device_asset SET row_key = ?2 WHERE row_key = ?1", row, fresh)
    return fresh
  }

  /// Days of photos that have only an instant, after the zone changed. The others carry their own wall clock.
  public func refreshDays(zone: TimeZone) throws {
    if try single("SELECT zone FROM device_state", row: { $0.textOrNil(0) }) == zone.identifier { return }
    for (table, only) in [("device_asset", ""), ("remote_asset", "WHERE local_date_time IS NULL")] {
      let moved = try query("SELECT row_key, created_at, group_day FROM \(table) \(only)") { row -> (Int64, Int64)? in
        let day = localDay(row.long(1), zone)
        return day == row.long(2) ? nil : (row.long(0), day)
      }
      for case let (row, day)? in moved { try execute("UPDATE \(table) SET group_day = ?2 WHERE row_key = ?1", row, day) }
    }
    try execute("UPDATE device_state SET zone = ?1", zone.identifier)
  }

  /// Everything up to `token` is indexed. In the write that stored the last of it. Nil under anything less than full access.
  public func setChangeToken(_ token: Data?) throws {
    try execute("UPDATE device_state SET change_token = ?1 WHERE change_token IS NOT ?1", token)
  }
}

extension Sql {
  public func changeToken() throws -> Data? { try single("SELECT change_token FROM device_state") { $0.blobOrNil(0) } ?? nil }

  /// Nil while the album is not known to exist: no complete sync of this session, or the album is gone.
  public func linkedAlbum(_ session: Session, _ album: String) throws -> RemoteId? {
    guard try isComplete(session) else { return nil }
    return try single("""
      SELECT l.remote_album_id FROM device_album_link l
      JOIN account a ON a.id = l.account JOIN remote_album r ON r.id = l.remote_album_id
      WHERE a.user_id = ?1 AND a.local = ?2 AND l.album_id = ?3
      """, session.account.userId, session.account.local, album) { $0.id(0) }
  }
}
