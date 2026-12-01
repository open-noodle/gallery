package de.opennoodle.gallery.core.db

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
) {
  // Identity is the id; arrays would compare by reference anyway.
  override fun equals(other: Any?) = other is RemoteAssetRow && other.id == id
  override fun hashCode() = id.hashCode()
}

/**
 * Writes assets and the columns derived from them.
 *
 * Row identity: an asset already stored keeps its row key. A new one takes the key of the row it replaces (same owner and
 * bytes under another id, as after a server restore), else that of the device file it is the upload of, else a new one. Only
 * [viewer]'s own assets continue a device row: a partner's identical photo is another photo.
 */
fun Transaction.upsertAssets(assets: Collection<RemoteAssetRow>, viewer: RemoteId, now: Long, zone: ZoneId) {
  if (assets.isEmpty()) return
  var next = reserveRowKeys(assets.size)
  for (asset in assets) {
    val id = asset.id.toBytes()
    val stored = single(STORED, id) { Stored(it) }
    val owner = asset.ownerId.toBytes()
    val rowKey = stored?.rowKey
      ?: single(REPLACED_ROW, owner, asset.checksum, asset.libraryId) { it.long(0) }
      ?: (if (asset.ownerId == viewer) single(DEVICE_ROW, asset.checksum) { it.long(0) } else null)
      ?: next++
    val createdAt = clampTime(asset.createdAt ?: stored?.createdAt ?: now)
    val day = asset.localDateTime?.let(::wallDay) ?: localDay(createdAt, zone)
    val deletedAt = asset.deletedAt?.let(::clampTime)
    run(
      UPSERT, rowKey, id, owner, asset.checksum, asset.name, asset.type, asset.visibility, createdAt,
      clampTime(asset.updatedAt ?: stored?.updatedAt ?: now), asset.uploadedAt?.let(::clampTime),
      asset.localDateTime?.let(::clampTime), deletedAt, asset.width, asset.height, asset.durationMs, asset.isFavorite,
      asset.isEdited, asset.livePhotoVideoId, asset.stackId, asset.libraryId, asset.thumbHash, day,
      thumbhashColor(asset.thumbHash),
    )
    val shownAsBefore = stored != null && stored.createdAt == createdAt && stored.day == day &&
      stored.visibility == asset.visibility && stored.deletedAt == deletedAt && stored.checksum.contentEquals(asset.checksum) &&
      stored.owner == asset.ownerId && stored.stack == asset.stackId && stored.library == asset.libraryId
    if (shownAsBefore) retile(rowKey) else rearranged()
  }
}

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
}

private const val STORED = "SELECT row_key, created_at, updated_at, group_day, visibility, deleted_at, checksum, owner_id, stack_id, " +
  "library_id FROM remote_asset WHERE id = ?1"

/** The viewer's favorite. An asset that is not here yet brings its own flag when it comes. */
fun Transaction.setFavorite(asset: RemoteId, favorite: Boolean) {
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
  "SELECT row_key FROM remote_asset WHERE owner_id = ?1 AND checksum = ?2 AND library_id IS ?3"

// Unless another of the viewer's assets already continues it: two rows on screen never share a key.
private const val DEVICE_ROW =
  "SELECT row_key FROM device_asset d WHERE checksum = ?1 " +
    "AND NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.row_key = d.row_key) ORDER BY row_key LIMIT 1"

// OR REPLACE is for the (owner, checksum) uniqueness; the row with this id is updated in place.
private const val UPSERT = """
INSERT OR REPLACE INTO remote_asset (
  row_key, id, owner_id, checksum, name, type, visibility, created_at, updated_at, uploaded_at, local_date_time, deleted_at,
  width, height, duration_ms, is_favorite, is_edited, live_photo_video_id, stack_id, library_id, thumb_hash, group_day, color,
  mark
) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23, $MARK)
ON CONFLICT (id) DO UPDATE SET
  owner_id = excluded.owner_id, checksum = excluded.checksum, name = excluded.name, type = excluded.type,
  visibility = excluded.visibility, created_at = excluded.created_at, updated_at = excluded.updated_at,
  uploaded_at = excluded.uploaded_at, local_date_time = excluded.local_date_time, deleted_at = excluded.deleted_at,
  width = excluded.width, height = excluded.height, duration_ms = excluded.duration_ms, is_favorite = excluded.is_favorite,
  is_edited = excluded.is_edited, live_photo_video_id = excluded.live_photo_video_id, stack_id = excluded.stack_id,
  library_id = excluded.library_id, thumb_hash = excluded.thumb_hash, group_day = excluded.group_day, color = excluded.color,
  mark = excluded.mark
"""
