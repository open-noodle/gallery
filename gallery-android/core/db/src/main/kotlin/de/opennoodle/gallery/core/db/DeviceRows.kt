package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import java.time.ZoneId

/** Writes to the device tables. What to scan, when to hash and what may be dropped is slice 7's. */

internal val AlbumSelection.text: String get() = name.lowercase()

internal fun albumSelection(text: String?): AlbumSelection = AlbumSelection.entries.firstOrNull { it.text == text } ?: AlbumSelection.None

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
fun Transaction.putDeviceAlbum(volume: String, bucketId: String, name: String, isCamera: Boolean, updatedAt: Long): Long {
  // An upsert would write the row again, and whoever watches albums would read them again after every scan.
  single(
    "SELECT album_key FROM device_album WHERE volume = ?1 AND bucket_id = ?2 AND name = ?3 AND is_camera = ?4 AND updated_at >= ?5",
    volume, bucketId, name, isCamera, updatedAt,
  ) { it.long(0) }?.let { return it }
  return single(
    "INSERT INTO device_album (volume, bucket_id, name, is_camera, updated_at) VALUES (?1, ?2, ?3, ?4, ?5) " +
      "ON CONFLICT (volume, bucket_id) DO UPDATE SET name = excluded.name, is_camera = excluded.is_camera, " +
      "updated_at = max(updated_at, excluded.updated_at) RETURNING album_key",
    volume, bucketId, name, isCamera, updatedAt,
  ) { it.long(0) }!!
}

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

/** Everything about a device file that a scan may change, as it is stored. */
private class StoredFile(row: Row) {
  val rowKey = row.long(0)
  val values = List(COLUMNS.size) { row.value(it + 1) }
  val day = row.long(COLUMNS.size + 1)
  val available = row.boolean(COLUMNS.size + 2)

  operator fun get(column: String): Any? = values[COLUMNS.indexOf(column)]

  companion object {
    /** In the order of [bound]. */
    val COLUMNS = listOf(
      "volume", "store_version", "media_id", "album_key", "name", "extension", "type", "playback_style", "size", "modified_at",
      "generation", "created_at", "width", "height", "duration_ms", "orientation", "is_favorite",
    )
    private val select = "SELECT row_key, ${COLUMNS.joinToString()}, group_day, available FROM device_asset"
    val BY_ID = "$select WHERE volume = ?1 AND store_version = ?2 AND media_id = ?3"
    val BY_NAME = "$select WHERE album_key = ?1 AND name = ?2 AND volume = ?3 AND store_version <> ?4 ORDER BY available DESC, row_key LIMIT 1"
  }
}

private fun DeviceAssetRow.bound(): Array<Any?> = arrayOf(
  key.volume, key.storeVersion, key.id, album, name, extension, type, playbackStyle, size, modifiedAt, generation, createdAt, width,
  height, durationMs, orientation, isFavorite,
)

/** As SQLite gives it back. */
private fun stored(value: Any?): Any? = when (value) {
  is Int -> value.toLong()
  is Boolean -> if (value) 1L else 0L
  else -> value
}

/**
 * Stores what a scan saw and returns the row key. A changed size or time makes it a new version: its checksum becomes the
 * previous one and it is hashed again. Where only the store's generation moved the checksum stays, to be checked when idle.
 * The store numbers everything anew when it is rebuilt: then the file with this folder and name is the one, and its generation
 * says nothing.
 *
 * A file that is not [present] only updates what is known of it. Null when nothing is.
 */
fun Transaction.putDeviceAsset(asset: DeviceAssetRow, zone: ZoneId, present: Boolean = true): Long? {
  val key = asset.key
  val day = localDay(asset.createdAt, zone)
  val known = single(StoredFile.BY_ID, key.volume, key.storeVersion, key.id, row = ::StoredFile)
  val stored = known ?: single(StoredFile.BY_NAME, asset.album, asset.name, key.volume, key.storeVersion, row = ::StoredFile)
  if (stored == null) {
    if (!present) return null
    val row = reserveRowKeys(1)
    execute(INSERT, *asset.bound(), row, day)
    return row
  }
  val before = stored.values
  val now = asset.bound().map(::stored)
  if (before == now && stored.day == day && stored.available == present) return stored.rowKey
  var row = stored.rowKey
  if (stored["size"] != asset.size || stored["modified_at"] != asset.modifiedAt) {
    row = newBytes(row)
  } else if (known != null && stored["generation"] != asset.generation) {
    run("UPDATE device_asset SET state = 'recheck' WHERE row_key = ?1 AND state = 'hashed'", row)
  }
  run(UPDATE, *asset.bound(), row, day, present)
  val inPlace = stored["created_at"] == asset.createdAt && stored.day == day && stored["album_key"] == asset.album
  if (inPlace && stored.available == present) retile(row) else rearranged()
  return row
}

private val INSERT = "INSERT INTO device_asset (${StoredFile.COLUMNS.joinToString()}, row_key, group_day, state, color) VALUES (" +
  (1..StoredFile.COLUMNS.size + 2).joinToString { "?$it" } + ", 'pending', 0)"

private val UPDATE = "UPDATE device_asset SET " +
  (StoredFile.COLUMNS + "row_key" + "group_day" + "available").withIndex().filter { it.value != "row_key" }
    .joinToString { (i, column) -> "$column = ?${i + 1}" } + " WHERE row_key = ?${StoredFile.COLUMNS.size + 1}"

/**
 * The file at [row] has other bytes now, and nothing is known of them. Returns its row key. The previous checksum is what the
 * server may hold: an edit of an edit that was never uploaded does not replace it (immich-31577, immich-31082).
 */
private fun Transaction.newBytes(row: Long): Long {
  execute("UPDATE device_asset SET $REMEMBER, checksum = NULL, state = 'pending', color = 0 WHERE row_key = ?1", row)
  execute("DELETE FROM device_hash_failure WHERE row_key = ?1", row)
  return leaveServerPhoto(row)
}

private const val REMEMBER = """previous_checksum = CASE
    WHEN EXISTS (
      SELECT 1 FROM remote_asset r WHERE r.checksum = device_asset.checksum
      AND r.owner_id = (SELECT a.user_id FROM sync_state s JOIN account a ON a.id = s.account)
    ) THEN checksum
    ELSE coalesce(previous_checksum, checksum)
  END"""

/** The server has the bytes [sha1] of the file at [row]. */
fun Transaction.rememberUploaded(row: Long, sha1: ByteArray) =
  run("UPDATE device_asset SET previous_checksum = ?2 WHERE row_key = ?1 AND previous_checksum IS NOT ?2", row, sha1)

/**
 * The hash of one version. Ignored, with false, when the file has changed since it was read, or is gone. A recheck that finds
 * other bytes keeps the old checksum as the previous one.
 */
fun Transaction.setChecksum(row: Long, size: Long, modifiedAt: Long, sha1: ByteArray): Boolean {
  val (state, checksum) = single(
    "SELECT state, checksum FROM device_asset WHERE row_key = ?1 AND size = ?2 AND modified_at = ?3", row, size, modifiedAt,
  ) { it.text(0) to it.blobOrNull(1) } ?: return false
  run("DELETE FROM device_hash_failure WHERE row_key = ?1", row)
  if (checksum.contentEquals(sha1)) {
    // A recheck that found what was known changes no photo.
    if (state == "recheck") run("UPDATE device_asset SET state = 'hashed' WHERE row_key = ?1", row)
    return true
  }
  var now = row
  if (checksum != null) {
    execute("UPDATE device_asset SET $REMEMBER, color = 0 WHERE row_key = ?1", row)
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
