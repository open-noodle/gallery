package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.backup.BackupTotals
import de.opennoodle.gallery.feature.backup.Case
import de.opennoodle.gallery.feature.backup.Mark
import de.opennoodle.gallery.feature.backup.Said
import de.opennoodle.gallery.feature.backup.mark
import de.opennoodle.gallery.feature.widget.ShelfBackup

/**
 * This phone's backup as the Backup widget and the tile show it (`specs/2026-12-15-native-widgets-design.md`, "4. Backup"), from what
 * the backup screen says: its mark gives the state, its sentence the reason when backup stopped. Null while nothing is known.
 * [lastUploadAt]: when the server last took a photo of this phone.
 */
fun widgetBackup(said: Said, totals: BackupTotals?, lastUploadAt: Long?, sentence: String): ShelfBackup? {
  if (said.case == Case.Loading || said.case == Case.SignedOut || said.case == Case.SessionEnded) return null
  val state = when (mark(said)) {
    Mark.Off -> "off"
    is Mark.Working -> "running"
    // Queued: it goes as soon as it can, and nothing is in the way.
    Mark.Waiting -> if (said.case == Case.Queued) "idle" else "paused"
    Mark.Attention, Mark.Failing -> "failed"
    Mark.Done, null -> "idle"
  }
  // The ring is of what is backed up and what goes next: what is left out, cannot be read or waits for an answer is neither.
  val done = totals?.let { it.backedUp + it.keptAsDuplicate + it.inServerTrash } ?: 0
  val waiting = totals?.let { it.waiting + it.confirming + it.hashing + it.failing.values.sum() } ?: 0
  return ShelfBackup(done + waiting, done, waiting, state, sentence.takeIf { state == "paused" || state == "failed" }, lastUploadAt)
}
