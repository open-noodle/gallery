package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.thumbhashColor
import de.opennoodle.gallery.core.model.RemoteId
import java.time.ZoneId

/** An asset as the stream brought it. Times are epoch milliseconds, [checksum] and [thumbHash] raw bytes. */
data class RemoteAssetRow(
  val id: RemoteId,
  val ownerId: RemoteId,
  val checksum: ByteArray,
  val name: String,
  val type: String,
  val visibility: String,
  /** fileCreatedAt. Null keeps what is stored, and is [now][Transaction.upsertAssets] for a new asset. */
  val createdAt: Long?,
  /** fileModifiedAt, the same. */
  val updatedAt: Long?,
  /** The server's own createdAt. */
  val uploadedAt: Long?,
  val localDateTime: Long?,
  val deletedAt: Long? = null,
  val width: Int? = null,
  val height: Int? = null,
  val durationMs: Long? = null,
  val isFavorite: Boolean = false,
  val isEdited: Boolean = false,
  val livePhotoVideoId: RemoteId? = null,
  val stackId: RemoteId? = null,
  val libraryId: RemoteId? = null,
  val thumbHash: ByteArray? = null,
  /** Null keeps what is stored: an event, or a server from before AI stars, does not say. */
  val isAiStarred: Boolean? = null,
) {
  // Identity is the id; arrays would compare by reference anyway.
  override fun equals(other: Any?) = other is RemoteAssetRow && other.id == id
  override fun hashCode() = id.hashCode()
}

/**
 * Writes assets and the columns derived from them.
 *
 * A video that is the moving part of a live photo is hidden, whichever of the two comes first.
 *
 * Row identity: an asset already stored keeps its row key. A new one takes the key of the row it replaces (same owner and
 * bytes under another id, as after a server restore), else that of the device file it is the upload of, else a new one. Only
 * [viewer]'s own assets continue a device row: a partner's identical photo is another photo.
 */
fun Transaction.upsertAssets(assets: Collection<RemoteAssetRow>, viewer: RemoteId, now: Long, zone: ZoneId) {
  if (assets.isEmpty()) return
  var next = reserveRowKeys(assets.size)
  val motionParts = assets.mapNotNullTo(HashSet()) { it.livePhotoVideoId }
  for (line in assets) {
    val asset = afterPatches(line)
    val id = asset.id.toBytes()
    val stored = single(STORED, id) { Stored(it) }
    val owner = asset.ownerId.toBytes()
    val sameBytes = stored != null && stored.owner == asset.ownerId && stored.library == asset.libraryId &&
      stored.checksum.contentEquals(asset.checksum)
    val replaced = if (sameBytes) null else single(REPLACED_ROW, owner, asset.checksum, asset.libraryId) { it.long(0) to it.id(1) }
    if (replaced != null && replaced.second != asset.id) {
      // DO UPDATE aborts on the other unique index, whatever OR says.
      if (stored != null) deleteAssets(listOf(replaced.second)) else deleteReplaced(replaced.second)
    }
    val rowKey = stored?.rowKey
      ?: replaced?.first
      ?: (if (asset.ownerId == viewer) single(DEVICE_ROW, asset.checksum) { it.long(0) } else null)
      ?: next++
    val createdAt = clampTime(asset.createdAt ?: stored?.createdAt ?: now)
    val day = asset.localDateTime?.let(::wallDay) ?: localDay(createdAt, zone)
    val deletedAt = asset.deletedAt?.let(::clampTime)
    val isMotionPart = asset.visibility != HIDDEN && (asset.id in motionParts || long(IS_MOTION_PART, id) != 0L)
    val visibility = if (isMotionPart) HIDDEN else asset.visibility
    run(
      UPSERT, rowKey, id, owner, asset.checksum, asset.name, asset.type, visibility, createdAt,
      clampTime(asset.updatedAt ?: stored?.updatedAt ?: now), asset.uploadedAt?.let(::clampTime),
      asset.localDateTime?.let(::clampTime), deletedAt, asset.width, asset.height, asset.durationMs, asset.isFavorite,
      asset.isEdited, asset.livePhotoVideoId, asset.stackId, asset.libraryId, asset.thumbHash, day,
      thumbhashColor(asset.thumbHash), asset.isAiStarred ?: stored?.isAiStarred ?: false,
    )
    val shownAsBefore = stored != null && stored.createdAt == createdAt && stored.day == day &&
      stored.visibility == visibility && stored.deletedAt == deletedAt && sameBytes && stored.stack == asset.stackId
    if (shownAsBefore) retile(rowKey) else rearranged()
  }
  for (part in motionParts) {
    val shown = single("SELECT row_key FROM remote_asset WHERE id = ?1 AND visibility <> '$HIDDEN'", part) { it.long(0) } ?: continue
    execute("UPDATE remote_asset SET visibility = '$HIDDEN' WHERE row_key = ?1", shown)
  }
}

private const val HIDDEN = "hidden"
private const val IS_MOTION_PART = "SELECT EXISTS (SELECT 1 FROM remote_asset WHERE live_photo_video_id = ?1)"

private class Stored(row: Row) {
  val rowKey = row.long(0)
  val createdAt = row.long(1)
  val updatedAt = row.long(2)
  val day = row.long(3)
  val visibility = row.text(4)
  val deletedAt = row.longOrNull(5)
  val checksum = row.blob(6)
  val owner = row.id(7)
  val stack = row.idOrNull(8)
  val library = row.idOrNull(9)
  val isAiStarred = row.boolean(10)
}

private const val STORED = "SELECT row_key, created_at, updated_at, group_day, visibility, deleted_at, checksum, owner_id, stack_id, " +
  "library_id, is_ai_starred FROM remote_asset WHERE id = ?1"

/** The viewer's favorite. An asset that is not here yet brings its own flag when it comes. */
/** Neither here nor, as far as this phone remembers, deleted for good: what an event may add without undoing a sync. */
fun Transaction.isUnknownAsset(id: RemoteId, owner: RemoteId, checksum: ByteArray): Boolean = long(
  "SELECT NOT EXISTS (SELECT 1 FROM remote_asset WHERE id = ?1) AND NOT EXISTS (SELECT 1 FROM remote_asset_gone WHERE owner_id = ?2 AND checksum = ?3)",
  id, owner, checksum,
) == 1L

fun Transaction.setFavorite(asset: RemoteId, favorite: Boolean) {
  if (!mayFavorite(asset, favorite)) return
  val row = single("SELECT row_key FROM remote_asset WHERE id = ?1 AND is_favorite <> ?2", asset, favorite) { it.long(0) } ?: return
  run("UPDATE remote_asset SET is_favorite = ?2 WHERE row_key = ?1", row, favorite)
  retile(row)
}

internal fun Transaction.reserveRowKeys(count: Int): Long {
  val first = long("SELECT next FROM row_sequence")
  execute("UPDATE row_sequence SET next = next + ?1", count)
  return first
}

private const val REPLACED_ROW =
  "SELECT row_key, id FROM remote_asset WHERE owner_id = ?1 AND checksum = ?2 AND library_id IS ?3"

// Unless another of the viewer's assets already continues it: two rows on screen never share a key.
private const val DEVICE_ROW =
  "SELECT row_key FROM device_asset d WHERE checksum = ?1 " +
    "AND NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.row_key = d.row_key) ORDER BY row_key LIMIT 1"

// OR REPLACE is for the (owner, checksum) uniqueness; the row with this id is updated in place.
private const val UPSERT = """
INSERT OR REPLACE INTO remote_asset (
  row_key, id, owner_id, checksum, name, type, visibility, created_at, updated_at, uploaded_at, local_date_time, deleted_at,
  width, height, duration_ms, is_favorite, is_edited, live_photo_video_id, stack_id, library_id, thumb_hash, group_day, color,
  is_ai_starred, mark
) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23, ?24, $MARK)
ON CONFLICT (id) DO UPDATE SET
  owner_id = excluded.owner_id, checksum = excluded.checksum, name = excluded.name, type = excluded.type,
  visibility = excluded.visibility, created_at = excluded.created_at, updated_at = excluded.updated_at,
  uploaded_at = excluded.uploaded_at, local_date_time = excluded.local_date_time, deleted_at = excluded.deleted_at,
  width = excluded.width, height = excluded.height, duration_ms = excluded.duration_ms, is_favorite = excluded.is_favorite,
  is_edited = excluded.is_edited, live_photo_video_id = excluded.live_photo_video_id, stack_id = excluded.stack_id,
  library_id = excluded.library_id, thumb_hash = excluded.thumb_hash, group_day = excluded.group_day, color = excluded.color,
  is_ai_starred = excluded.is_ai_starred, mark = excluded.mark
"""
