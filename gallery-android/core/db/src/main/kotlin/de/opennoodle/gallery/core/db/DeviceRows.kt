package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import java.time.ZoneId

/** Writes to the device tables. What to scan, when to hash and what may be dropped is slice 7's. */

enum class AlbumSelection(internal val text: String) { Selected("selected"), None("none"), Excluded("excluded") }

/** A MediaStore row. */
data class DeviceAssetRow(
  val key: DeviceKey,
  val album: Long,
  val name: String,
  val extension: String,
  val type: String,
  val playbackStyle: String,
  val size: Long,
  val modifiedAt: Long,
  val generation: Long,
  val createdAt: Long,
  val width: Int? = null,
  val height: Int? = null,
  val durationMs: Long? = null,
  val orientation: Int = 0,
  val isFavorite: Boolean = false,
)

/** Stores or updates an album and returns its key. */
fun Transaction.putDeviceAlbum(volume: String, bucketId: String, name: String, isCamera: Boolean, updatedAt: Long): Long = single(
  "INSERT INTO device_album (volume, bucket_id, name, is_camera, updated_at) VALUES (?1, ?2, ?3, ?4, ?5) " +
    "ON CONFLICT (volume, bucket_id) DO UPDATE SET name = excluded.name, is_camera = excluded.is_camera, " +
    "updated_at = excluded.updated_at RETURNING album_key",
  volume, bucketId, name, isCamera, updatedAt,
) { it.long(0) }!!

fun Transaction.chooseAlbum(account: AccountKey, volume: String, bucketId: String, selection: AlbumSelection) = execute(
  "INSERT INTO device_album_choice VALUES (?1, ?2, ?3, ?4) " +
    "ON CONFLICT (account, volume, bucket_id) DO UPDATE SET selection = excluded.selection",
  accountId(account), volume, bucketId, selection.text,
)

fun Transaction.linkAlbum(account: AccountKey, volume: String, bucketId: String, remoteAlbum: RemoteId) = execute(
  "INSERT INTO device_album_link VALUES (?1, ?2, ?3, ?4, 0) " +
    "ON CONFLICT (account, volume, bucket_id) DO UPDATE SET remote_album_id = excluded.remote_album_id, seen = 0",
  accountId(account), volume, bucketId, remoteAlbum,
)

/** Null while the album is not known to exist: no complete sync of this session, or the album is gone. */
fun Sql.linkedAlbum(session: Session, volume: String, bucketId: String): RemoteId? =
  if (!isComplete(session)) null else single(
    "SELECT l.remote_album_id FROM device_album_link l JOIN account a ON a.id = l.account JOIN remote_album r ON r.id = l.remote_album_id " +
      "WHERE a.user_id = ?1 AND a.local = ?2 AND l.volume = ?3 AND l.bucket_id = ?4",
    session.account.userId, session.account.local, volume, bucketId,
  ) { it.id(0) }

/**
 * Stores what a scan saw and returns the row key. A changed size or time makes it a new version: its checksum becomes the
 * previous one and it is hashed again. Where only the store's generation moved the checksum stays, to be checked when idle.
 */
fun Transaction.putDeviceAsset(asset: DeviceAssetRow, zone: ZoneId): Long {
  val key = asset.key
  val day = localDay(asset.createdAt, zone)
  val stored = single(
    "SELECT row_key, size, modified_at, generation, state, created_at, group_day, album_key FROM device_asset " +
      "WHERE volume = ?1 AND store_version = ?2 AND media_id = ?3",
    key.volume, key.storeVersion, key.id,
  ) { row -> List(8) { row.value(it) } }
  if (stored == null) {
    val row = reserveRowKeys(1)
    execute(
      "INSERT INTO device_asset (row_key, volume, store_version, media_id, album_key, name, extension, type, playback_style, " +
        "size, modified_at, generation, created_at, width, height, duration_ms, orientation, is_favorite, state, group_day, color) " +
        "VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, 'pending', ?19, 0)",
      row, key.volume, key.storeVersion, key.id, asset.album, asset.name, asset.extension, asset.type, asset.playbackStyle,
      asset.size, asset.modifiedAt, asset.generation, asset.createdAt, asset.width, asset.height, asset.durationMs,
      asset.orientation, asset.isFavorite, day,
    )
    return row
  }
  var row = stored[0] as Long
  if (stored[1] != asset.size || stored[2] != asset.modifiedAt) {
    execute(
      "UPDATE device_asset SET previous_checksum = coalesce(checksum, previous_checksum), checksum = NULL, state = 'pending', " +
        "color = 0 WHERE row_key = ?1",
      row,
    )
    row = leaveServerPhoto(row)
  } else if (stored[3] != asset.generation) {
    run("UPDATE device_asset SET state = 'recheck' WHERE row_key = ?1 AND state = 'hashed'", row)
  }
  run(
    "UPDATE device_asset SET album_key = ?2, name = ?3, extension = ?4, type = ?5, playback_style = ?6, size = ?7, " +
      "modified_at = ?8, generation = ?9, created_at = ?10, width = ?11, height = ?12, duration_ms = ?13, orientation = ?14, " +
      "is_favorite = ?15, group_day = ?16 WHERE row_key = ?1",
    row, asset.album, asset.name, asset.extension, asset.type, asset.playbackStyle, asset.size, asset.modifiedAt,
    asset.generation, asset.createdAt, asset.width, asset.height, asset.durationMs, asset.orientation, asset.isFavorite, day,
  )
  if (stored[5] == asset.createdAt && stored[6] == day && stored[7] == asset.album) retile(row) else rearranged()
  return row
}

/**
 * The hash of one version. Ignored, with false, when the file has changed since it was read, or is gone. A recheck that finds
 * other bytes keeps the old checksum as the previous one.
 */
fun Transaction.setChecksum(row: Long, size: Long, modifiedAt: Long, sha1: ByteArray): Boolean {
  val (state, checksum) = single(
    "SELECT state, checksum FROM device_asset WHERE row_key = ?1 AND size = ?2 AND modified_at = ?3", row, size, modifiedAt,
  ) { it.text(0) to it.blobOrNull(1) } ?: return false
  if (checksum.contentEquals(sha1)) {
    // A recheck that found what was known changes no photo.
    if (state == "recheck") run("UPDATE device_asset SET state = 'hashed' WHERE row_key = ?1", row)
    return true
  }
  var now = row
  if (checksum != null) {
    execute("UPDATE device_asset SET previous_checksum = checksum, color = 0 WHERE row_key = ?1", row)
    now = leaveServerPhoto(row)
  }
  execute("UPDATE device_asset SET checksum = ?2, state = 'hashed' WHERE row_key = ?1", now, sha1)
  return true
}

/** The file at [row] has other bytes now. A server photo that continued it keeps the key; the file becomes another photo. */
private fun Transaction.leaveServerPhoto(row: Long): Long {
  if (long("SELECT count(*) FROM remote_asset WHERE row_key = ?1", row) == 0L) return row
  val fresh = reserveRowKeys(1)
  execute("UPDATE device_asset SET row_key = ?2 WHERE row_key = ?1", row, fresh)
  return fresh
}

/** Days of photos that have only an instant, after the zone changed. The others carry their own wall clock. */
fun Transaction.refreshDays(zone: ZoneId) {
  if (single("SELECT zone FROM device_state") { it.textOrNull(0) } == zone.id) return
  for ((table, where) in listOf("device_asset" to "", "remote_asset" to "WHERE local_date_time IS NULL")) {
    val moved = query("SELECT row_key, created_at, group_day FROM $table $where") {
      Triple(it.long(0), localDay(it.long(1), zone), it.long(2))
    }.filter { (_, day, stored) -> day != stored }
    for ((row, day) in moved) execute("UPDATE $table SET group_day = ?2 WHERE row_key = ?1", row, day)
  }
  execute("UPDATE device_state SET zone = ?1", zone.id)
}
