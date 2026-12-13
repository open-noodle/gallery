package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.backup.BackgroundRun
import de.opennoodle.gallery.core.backup.BackupStatus
import de.opennoodle.gallery.core.backup.BackupTotals

/** Backup while no screen is up. */
data class Background(
  /** It goes on when the app is left. */
  val carriesOn: Boolean = true,
  /** When all that is chosen was last backed up, as far as is known. */
  val goodAt: Long? = null,
  /** When backup was turned on for this account, as far as is known. */
  val armedAt: Long? = null,
  val pausedUntil: Long? = null,
  /** Nothing could run from then to this start of the app. */
  val interruptedAt: Long? = null,
  val forceStopped: Boolean = false,
  /** The newest first. */
  val runs: List<BackgroundRun> = emptyList(),
) {
  /** Where "nothing whole for days" counts from: the last whole backup, else when it was turned on, as the alarm counts. */
  val staleSince: Long? get() = goodAt ?: armedAt
}

/** Everything the screens are told about backup. Null is what is not known yet. */
data class Situation(
  val status: BackupStatus?,
  val albums: List<DeviceAlbum>?,
  val index: IndexStatus?,
  val hashing: HashStatus?,
  val link: ServerLink?,
  val sync: SyncStatus,
  val background: Background,
  val now: Long,
) {
  val chosen: List<DeviceAlbum> get() = albums.orEmpty().filter { it.selection == AlbumSelection.Selected }

  companion object {
    val Unknown = Situation(null, null, null, null, null, SyncStatus(), Background(), 0)
  }
}

/** What has not come to its end: none of it is backed up, and none of it is for the user to settle. */
internal val BackupTotals.pending: Int get() = waiting + confirming

internal val BackupTotals.failingCount: Int get() = failing.values.sum()

/** Files that have no checksum because they cannot be read for now. The hasher has nothing else left to do. */
internal fun hashingIsStuck(hashing: HashStatus?): Boolean =
  hashing != null && hashing.phase == HashPhase.UpToDate && hashing.counts.waiting == 0

/** Whether what is on this phone is known as of this start of the app. */
internal fun phoneIsKnown(index: IndexStatus?): Boolean = index?.completedAt != null && index.phase !is IndexPhase.Failed
