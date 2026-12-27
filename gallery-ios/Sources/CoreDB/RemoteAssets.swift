import CoreModel
import Foundation

/// An asset as the stream brought it. Times are epoch milliseconds, `checksum` and `thumbHash` raw bytes.
public struct RemoteAssetRow: Sendable {
  public var id: RemoteId
  public var ownerId: RemoteId
  public var checksum: Data
  public var name: String
  public var type: String
  public var visibility: String
  /// fileCreatedAt. Nil keeps what is stored, and is `now` for a new asset.
  public var createdAt: Int64?
  /// fileModifiedAt, the same.
  public var updatedAt: Int64?
  /// The server's own createdAt.
  public var uploadedAt: Int64?
  public var localDateTime: Int64?
  public var deletedAt: Int64?
  public var width: Int?
  public var height: Int?
  public var durationMs: Int64?
  public var isFavorite = false
  public var isEdited = false
  public var livePhotoVideoId: RemoteId?
  public var stackId: RemoteId?
  public var libraryId: RemoteId?
  public var thumbHash: Data?
  /// Nil keeps what is stored: an event, or a server from before AI stars, does not say.
  public var isAiStarred: Bool?

  public init(
    id: RemoteId, ownerId: RemoteId, checksum: Data, name: String, type: String, visibility: String, createdAt: Int64?,
    updatedAt: Int64?
  ) {
    self.id = id
    self.ownerId = ownerId
    self.checksum = checksum
    self.name = name
    self.type = type
    self.visibility = visibility
    self.createdAt = createdAt
    self.updatedAt = updatedAt
  }
}

extension Transaction {
  /// Writes assets and the columns derived from them.
  ///
  /// A video that is the moving part of a live photo is hidden, whichever of the two comes first.
  ///
  /// Row identity: an asset already stored keeps its row key. A new one takes the key of the row it replaces (same owner and
  /// bytes under another id, as after a server restore), else that of the device photo it is the upload of, else a new one.
  /// Only `viewer`'s own assets continue a device row: a partner's identical photo is another photo.
  public func upsertAssets(_ assets: [RemoteAssetRow], viewer: RemoteId, now: Int64, zone: TimeZone) throws {
    if assets.isEmpty { return }
    var next = try reserveRowKeys(assets.count)
    let motionParts = Set(assets.compactMap(\.livePhotoVideoId))
    for line in assets {
      let asset = try afterPatches(line)
      let stored = try single(storedAsset, asset.id, row: Stored.init)
      let sameBytes = stored.map {
        $0.owner == asset.ownerId && $0.library == asset.libraryId && $0.checksum == asset.checksum
      } ?? false
      let replaced = sameBytes
        ? nil : try single(replacedRow, asset.ownerId, asset.checksum, asset.libraryId) { (row: $0.long(0), id: $0.id(1)) }
      if let replaced, replaced.id != asset.id {
        // DO UPDATE aborts on the other unique index, whatever OR says.
        if stored != nil { try deleteAssets([replaced.id]) } else { try deleteAbout(replaced.id) }
      }
      var key = stored?.rowKey ?? replaced?.row
      if key == nil, asset.ownerId == viewer { key = try single(deviceRow, asset.checksum) { $0.long(0) } }
      if key == nil { next += 1 }
      let rowKey = key ?? next - 1
      let createdAt = clampTime(asset.createdAt ?? stored?.createdAt ?? now)
      let day = asset.localDateTime.map(wallDay) ?? localDay(createdAt, zone)
      let deletedAt = asset.deletedAt.map(clampTime)
      let isMotionPart = try asset.visibility != hidden && (motionParts.contains(asset.id) || long(isMotionPartOf, asset.id) != 0)
      let visibility = isMotionPart ? hidden : asset.visibility
      try run(
        upsertAsset, rowKey, asset.id, asset.ownerId, asset.checksum, asset.name, asset.type, visibility, createdAt,
        clampTime(asset.updatedAt ?? stored?.updatedAt ?? now), asset.uploadedAt.map(clampTime),
        asset.localDateTime.map(clampTime), deletedAt, asset.width, asset.height, asset.durationMs, asset.isFavorite,
        asset.isEdited, asset.livePhotoVideoId, asset.stackId, asset.libraryId, asset.thumbHash, day, Int(thumbhashColor(asset.thumbHash)),
        asset.isAiStarred ?? stored?.isAiStarred ?? false
      )
      let shownAsBefore = stored.map {
        $0.createdAt == createdAt && $0.day == day && $0.visibility == visibility && $0.deletedAt == deletedAt && sameBytes
          && $0.stack == asset.stackId
      } ?? false
      if shownAsBefore { retile(rowKey) } else { rearranged() }
    }
    for part in motionParts {
      let visible = "SELECT row_key FROM remote_asset WHERE id = ?1 AND visibility <> '\(hidden)'"
      guard let shown = try single(visible, part, row: { $0.long(0) }) else { continue }
      try execute("UPDATE remote_asset SET visibility = '\(hidden)' WHERE row_key = ?1", shown)
    }
  }

  /// The viewer's favorite. An asset that is not here yet brings its own flag when it comes.
  public func setFavorite(_ asset: RemoteId, _ favorite: Bool) throws {
    guard try mayFavorite(asset, favorite) else { return }
    let other = "SELECT row_key FROM remote_asset WHERE id = ?1 AND is_favorite <> ?2"
    guard let row = try single(other, asset, favorite, row: { $0.long(0) }) else { return }
    try run("UPDATE remote_asset SET is_favorite = ?2 WHERE row_key = ?1", row, favorite)
    retile(row)
  }

  func reserveRowKeys(_ count: Int) throws -> Int64 {
    let first = try long("SELECT next FROM row_sequence")
    try execute("UPDATE row_sequence SET next = next + ?1", count)
    return first
  }
}

private let hidden = "hidden"
private let isMotionPartOf = "SELECT EXISTS (SELECT 1 FROM remote_asset WHERE live_photo_video_id = ?1)"

private struct Stored {
  let rowKey: Int64
  let createdAt: Int64
  let updatedAt: Int64
  let day: Int64
  let visibility: String
  let deletedAt: Int64?
  let checksum: Data
  let owner: RemoteId
  let stack: RemoteId?
  let library: RemoteId?
  let isAiStarred: Bool

  init(_ row: Row) {
    rowKey = row.long(0)
    createdAt = row.long(1)
    updatedAt = row.long(2)
    day = row.long(3)
    visibility = row.text(4)
    deletedAt = row.longOrNil(5)
    checksum = row.blob(6)
    owner = row.id(7)
    stack = row.idOrNil(8)
    library = row.idOrNil(9)
    isAiStarred = row.bool(10)
  }
}

private let storedAsset = """
  SELECT row_key, created_at, updated_at, group_day, visibility, deleted_at, checksum, owner_id, stack_id, library_id,
    is_ai_starred
  FROM remote_asset WHERE id = ?1
  """

private let replacedRow = "SELECT row_key, id FROM remote_asset WHERE owner_id = ?1 AND checksum = ?2 AND library_id IS ?3"

// Unless another of the viewer's assets already continues it: two rows on screen never share a key.
private let deviceRow = """
  SELECT row_key FROM device_asset d WHERE checksum = ?1
  AND NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.row_key = d.row_key) ORDER BY row_key LIMIT 1
  """

// OR REPLACE is for the (owner, checksum) uniqueness; the row with this id is updated in place.
private let upsertAsset = """
  INSERT OR REPLACE INTO remote_asset (
    row_key, id, owner_id, checksum, name, type, visibility, created_at, updated_at, uploaded_at, local_date_time, deleted_at,
    width, height, duration_ms, is_favorite, is_edited, live_photo_video_id, stack_id, library_id, thumb_hash, group_day, color,
    is_ai_starred, mark
  ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23, ?24,
    \(mark))
  ON CONFLICT (id) DO UPDATE SET
    owner_id = excluded.owner_id, checksum = excluded.checksum, name = excluded.name, type = excluded.type,
    visibility = excluded.visibility, created_at = excluded.created_at, updated_at = excluded.updated_at,
    uploaded_at = excluded.uploaded_at, local_date_time = excluded.local_date_time, deleted_at = excluded.deleted_at,
    width = excluded.width, height = excluded.height, duration_ms = excluded.duration_ms, is_favorite = excluded.is_favorite,
    is_edited = excluded.is_edited, live_photo_video_id = excluded.live_photo_video_id, stack_id = excluded.stack_id,
    library_id = excluded.library_id, thumb_hash = excluded.thumb_hash, group_day = excluded.group_day, color = excluded.color,
    is_ai_starred = excluded.is_ai_starred, mark = excluded.mark
  """
