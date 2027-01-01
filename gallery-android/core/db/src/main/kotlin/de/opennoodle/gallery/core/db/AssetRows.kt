package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey

/**
 * Details of [rows], in their order, without those that are gone or locked. A server row comes with one device file of the same
 * bytes; [deviceFirst] asks for the files themselves, as a device album shows them, and a match of the viewer's own.
 */
fun Sql.assetDetails(rows: Collection<RowKey>, account: AccountKey?, deviceFirst: Boolean = false): List<AssetDetails> {
  if (rows.isEmpty()) return emptyList()
  val keys = rows.filter { it.high == 0L }.joinToString(",", "[", "]") { it.low.toString() }
  val found = HashMap<Long, AssetDetails>(rows.size * 2)
  if (deviceFirst) {
    query(FILES_FIRST, keys, account?.userId) { it.fileDetails(account?.userId) }.forEach { found[it.ref.row.low] = it }
  } else {
    // A key on both sides is one photo, and the server's row says whether it may be shown.
    val locked = HashSet<Long>()
    query(SERVER_ROWS, keys) { row ->
      if (row.text(VISIBILITY) == "locked") null.also { locked += row.long(KEY) } else row.serverDetails()
    }.forEach { if (it != null) found[it.ref.row.low] = it }
    query(FILES, keys) { it.fileDetails() }.forEach { if (it.ref.row.low !in locked) found.putIfAbsent(it.ref.row.low, it) }
  }
  return rows.mapNotNull { if (it.high == 0L) found[it.low] else null }
}

/** The same of the locked folder: the viewer's own locked photos among [rows], and no others. */
fun Sql.lockedDetails(rows: Collection<RowKey>, account: AccountKey): List<AssetDetails> {
  val found = serverRows(rows)
    .filter { it.visibility == AssetVisibility.Locked && it.owner == account.userId && it.deletedAt == null }.associateBy { it.ref.row }
  return rows.mapNotNull(found::get)
}

internal fun Sql.serverRows(rows: Collection<RowKey>): List<AssetDetails> =
  query(SERVER_ROWS, rows.filter { it.high == 0L }.joinToString(",", "[", "]") { it.low.toString() }) { it.serverDetails() }

private const val KEY = 0
private const val VISIBILITY = 15

private fun Row.serverDetails(): AssetDetails {
  val kind = kind(text(3))
  val motion = idOrNull(14)
  val duration = longOrNull(9)
  return AssetDetails(
    AssetRef(RowKey(0, long(KEY)), id(1), deviceKey(20)),
    owner = id(2),
    kind = kind,
    name = text(4),
    createdAt = long(5),
    localDateTime = longOrNull(6),
    width = longOrNull(7)?.toInt(),
    height = longOrNull(8)?.toInt(),
    durationMs = duration,
    isFavorite = boolean(10),
    isEdited = boolean(11),
    motionVideo = motion,
    isMotion = motion != null,
    isAnimated = kind == AssetKind.Image && motion == null && duration != null && duration > 0,
    visibility = AssetVisibility.entries.firstOrNull { it.name.equals(text(VISIBILITY), ignoreCase = true) },
    deletedAt = longOrNull(16),
    uploadedAt = longOrNull(17),
    stack = idOrNull(12),
    library = idOrNull(13),
    thumbHash = blobOrNull(18),
    deviceVersion = longOrNull(23)?.let { version(it, long(24)) },
    orientation = 0,
    isStackTop = boolean(25),
  )
}

/** [viewer]: whose own photo a matched server row (column 14) is, as `FILES_FIRST` matches only the viewer's. */
private fun Row.fileDetails(viewer: RemoteId? = null): AssetDetails {
  val style = text(13)
  val remote = idOrNull(14)
  return AssetDetails(
    AssetRef(RowKey(0, long(KEY)), remote, deviceKey(1)),
    owner = viewer?.takeIf { remote != null },
    kind = kind(text(4)),
    name = text(5),
    createdAt = long(6),
    localDateTime = null,
    width = longOrNull(7)?.toInt(),
    height = longOrNull(8)?.toInt(),
    durationMs = longOrNull(9),
    isFavorite = boolean(10),
    isEdited = false,
    motionVideo = null,
    isMotion = style == "livePhoto",
    isAnimated = style == "imageAnimated",
    visibility = null,
    deletedAt = null,
    uploadedAt = null,
    stack = null,
    library = null,
    thumbHash = null,
    deviceVersion = version(long(11), long(12)),
    orientation = long(15).toInt(),
  )
}

private fun Row.deviceKey(from: Int): DeviceKey? = textOrNull(from)?.let { DeviceKey(it, text(from + 1), long(from + 2)) }

private fun version(size: Long, modifiedAt: Long) = modifiedAt * 31 + size

private fun kind(type: String) = when (type) {
  "image" -> AssetKind.Image
  "video" -> AssetKind.Video
  else -> AssetKind.Other
}

// ownership is not asked: these are rows of a snapshot, which has asked.
private const val SERVER_ROWS = """
SELECT r.row_key, r.id, r.owner_id, r.type, r.name, r.created_at, r.local_date_time, r.width, r.height, r.duration_ms,
  r.is_favorite, r.is_edited, r.stack_id, r.library_id, r.live_photo_video_id, r.visibility, r.deleted_at, r.uploaded_at,
  r.thumb_hash, NULL, d.volume, d.store_version, d.media_id, d.size, d.modified_at,
  r.id IS (SELECT s.primary_asset_id FROM stack s WHERE s.id = r.stack_id)
FROM json_each(?1) k CROSS JOIN remote_asset r ON r.row_key = k.value
LEFT JOIN device_asset d ON d.row_key = (
  SELECT e.row_key FROM device_asset e WHERE e.checksum = r.checksum ORDER BY e.available DESC, e.row_key LIMIT 1
)"""

private const val FILE_COLUMNS = """d.row_key, d.volume, d.store_version, d.media_id, d.type, d.name, d.created_at, d.width, d.height,
  d.duration_ms, d.is_favorite, d.size, d.modified_at, d.playback_style"""

private const val FILES = """
SELECT $FILE_COLUMNS, NULL, d.orientation FROM json_each(?1) k CROSS JOIN device_asset d ON d.row_key = k.value"""

private const val FILES_FIRST = """
SELECT $FILE_COLUMNS, (
  SELECT r.id FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?2 AND r.visibility <> 'locked' LIMIT 1
), d.orientation
FROM json_each(?1) k CROSS JOIN device_asset d ON d.row_key = k.value"""
