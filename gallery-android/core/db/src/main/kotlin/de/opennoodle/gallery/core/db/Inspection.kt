package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.Inspected
import de.opennoodle.gallery.core.api.StoredFacts
import de.opennoodle.gallery.core.api.StoredIn
import java.time.Instant
import java.util.Base64
import java.util.Locale

/** What is stored of the photo at [row] and of those with its bytes (`asset_troubleshoot.page.dart`). */
internal fun Sql.inspect(row: Long): Inspected? {
  val server = single("$REMOTE WHERE r.row_key = ?1", row, row = ::RemoteFacts)
  if (server?.isLocked == true) return null
  val device = single("$DEVICE WHERE d.row_key = ?1", row, row = ::DeviceFacts)
  val name = (server ?: device ?: return null).name
  val checksum = server?.checksum ?: device?.checksum
  // The copy on the phone of a locked photo is not shown either.
  if (server == null && checksum != null && long("SELECT EXISTS (SELECT 1 FROM remote_asset WHERE checksum = ?1 AND visibility = 'locked')", checksum) != 0L) return null
  val own = listOfNotNull(server, device)
  val others = if (checksum == null) emptyList() else {
    query("$DEVICE WHERE d.checksum = ?1 AND d.row_key <> ?2 ORDER BY d.row_key", checksum, row, row = ::DeviceFacts) +
      query("$REMOTE WHERE r.checksum = ?1 AND r.row_key <> ?2 AND r.visibility <> 'locked' ORDER BY r.row_key", checksum, row, row = ::RemoteFacts)
  }
  val localId = device?.localId
  return Inspected(name, checksum != null, own.map { it.stored(localId, server?.id) }, others.map { it.stored(null, null) })
}

private const val REMOTE = """SELECT r.id, r.owner_id, r.checksum, r.name, r.type, r.visibility, r.created_at, r.updated_at, r.uploaded_at, r.local_date_time,
  r.deleted_at, r.width, r.height, r.duration_ms, r.is_favorite, r.is_edited, r.live_photo_video_id, r.stack_id, r.library_id, r.thumb_hash, e.asset_id IS NOT NULL,
  e.file_size, e.description, e.date_time_original, e.time_zone, e.make, e.model, e.lens, e.f_number, e.focal_length, e.iso, e.exposure_time, e.latitude, e.longitude,
  e.city, e.state, e.country FROM remote_asset r LEFT JOIN remote_exif e ON e.asset_id = r.id"""

private const val DEVICE = """SELECT d.volume, d.store_version, d.media_id, d.name, d.type, d.playback_style, d.size, d.modified_at, d.generation, d.created_at, d.width,
  d.height, d.duration_ms, d.orientation, d.is_favorite, d.state, d.checksum, d.previous_checksum, d.available, a.name, f.reason, f.attempts
  FROM device_asset d JOIN device_album a ON a.album_key = d.album_key LEFT JOIN device_hash_failure f ON f.row_key = d.row_key"""

private sealed interface Facts {
  val name: String
  val checksum: ByteArray?
  fun stored(localId: String?, remoteId: String?): StoredFacts
}

private class RemoteFacts(row: Row) : Facts {
  val id = row.id(0).toString()
  val isLocked = row.text(5) == "locked"
  override val name = row.text(3)
  override val checksum: ByteArray = row.blob(2)
  private val facts = listOf(
    "Owner ID" to row.id(1).toString(),
    "Name" to name,
    "Checksum" to base64(checksum),
    "Type" to row.text(4),
    "Visibility" to row.text(5),
    "Created At" to time(row, 6),
    "Updated At" to time(row, 7),
    "Uploaded At" to time(row, 8),
    "Local Date Time" to time(row, 9)?.removeSuffix("Z"),
    "Deleted At" to time(row, 10),
    "Width" to number(row, 11),
    "Height" to number(row, 12),
    "Duration" to number(row, 13)?.let { "$it ms" },
    "Is Favorite" to "${row.boolean(14)}",
    "Is Edited" to "${row.boolean(15)}",
    "Live Photo Video ID" to row.blobOrNull(16)?.let { "${row.id(16)}" },
    "Stack ID" to row.blobOrNull(17)?.let { "${row.id(17)}" },
    "Library ID" to row.blobOrNull(18)?.let { "${row.id(18)}" },
    "Thumb Hash" to row.blobOrNull(19)?.let(::base64),
  ) + if (!row.boolean(20)) listOf("EXIF" to null) else listOf(
    "File Size" to row.longOrNull(21)?.let { String.format(Locale.ROOT, "%.2f MB", it / 1024.0 / 1024.0) },
    "Description" to row.textOrNull(22)?.ifEmpty { null },
    "Date Taken" to time(row, 23),
    "Time Zone" to row.textOrNull(24),
    "Camera Make" to row.textOrNull(25),
    "Camera Model" to row.textOrNull(26),
    "Lens" to row.textOrNull(27),
    "F-Number" to row.textOrNull(28)?.let { "f/$it" },
    "Focal Length" to row.textOrNull(29)?.let { "$it mm" },
    "ISO" to number(row, 30),
    "Exposure Time" to row.textOrNull(31),
    "GPS Coordinates" to row.textOrNull(32)?.let { "$it, ${row.textOrNull(33)}" },
    "Location" to listOfNotNull(row.textOrNull(34), row.textOrNull(35), row.textOrNull(36)).filter(String::isNotEmpty).joinToString().ifEmpty { null },
  )

  override fun stored(localId: String?, remoteId: String?) = StoredFacts(StoredIn.Server, listOf("Remote ID" to id, "Local ID" to localId) + facts)
}

private class DeviceFacts(row: Row) : Facts {
  val localId = "${row.text(0)}/${row.long(2)} (${row.text(1)})"
  override val name = row.text(3)
  override val checksum: ByteArray? = row.blobOrNull(16)
  private val facts = listOf(
    "Name" to name,
    "Checksum" to checksum?.let(::base64),
    "Previous Checksum" to row.blobOrNull(17)?.let(::base64),
    "Hash State" to row.text(15),
    "Hash Failure" to row.textOrNull(20)?.let { "$it (${row.long(21)})" },
    "Orientation" to "${row.long(13)}",
    "Type" to row.text(4),
    "Playback Style" to row.text(5),
    "Created At" to time(row, 9),
    "Updated At" to time(row, 7),
    "Generation" to "${row.long(8)}",
    "File Size" to "${row.long(6)}",
    "Width" to number(row, 10),
    "Height" to number(row, 11),
    "Duration" to number(row, 12)?.let { "$it ms" },
    "Is Favorite" to "${row.boolean(14)}",
    "Available" to "${row.boolean(18)}",
    "Album" to row.text(19),
  )

  override fun stored(localId: String?, remoteId: String?) = StoredFacts(StoredIn.Device, listOf("Local ID" to this.localId, "Remote ID" to remoteId) + facts)
}

private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

private fun time(row: Row, column: Int): String? = row.longOrNull(column)?.let { Instant.ofEpochMilli(it).toString() }

private fun number(row: Row, column: Int): String? = row.longOrNull(column)?.toString()
