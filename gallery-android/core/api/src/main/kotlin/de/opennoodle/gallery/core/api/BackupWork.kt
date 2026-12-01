package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey

/** Where the last page ended. Opaque to everyone but the core. */
data class BackupCursor(val createdAt: Long, val row: Long)

/**
 * A device file that the server, as far as the last complete sync knows, does not have. [size], [modifiedAt] and [generation]
 * are its version; [sha1] is null until that version is hashed.
 */
class BackupItem(
  val row: RowKey,
  val device: DeviceKey,
  val name: String,
  val sha1: ByteArray?,
  val previousSha1: ByteArray?,
  val size: Long,
  val modifiedAt: Long,
  val generation: Long,
  val createdAt: Long,
)

sealed interface BackupWork {
  /** No complete sync in this session yet. Nothing may be planned: every photo would look missing. */
  data object Checking : BackupWork

  /** [next] is null on the last page. */
  class Page(val items: List<BackupItem>, val next: BackupCursor?) : BackupWork
}

/**
 * Files of the albums selected for backup. [total] = [backedUp] + [inServerTrash] + [waiting] + [unreadable]; [unsupported]
 * are outside it. [hashing] are those of [waiting] without a checksum yet. What only the upload journal knows (accepted,
 * resolved duplicates) still counts as waiting here.
 */
data class BackupCounts(
  val total: Int,
  val backedUp: Int,
  val inServerTrash: Int,
  val waiting: Int,
  val hashing: Int,
  val unreadable: Int,
  val unsupported: Int,
)

sealed interface BackupSummary {
  data object Checking : BackupSummary

  data class Known(val counts: BackupCounts) : BackupSummary
}
