package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.backup.AttemptError
import de.opennoodle.gallery.core.backup.BackupTotals
import de.opennoodle.gallery.feature.backup.Case
import de.opennoodle.gallery.feature.backup.Said
import de.opennoodle.gallery.feature.widget.ShelfBackup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the Backup widget and the tile are told of backup, from what its screen says. */
class WidgetBackupTest {
  private val totals = BackupTotals(
    total = 2400, backedUp = 2300, inServerTrash = 1, confirming = 2, keptAsDuplicate = 40, needsAttention = 3, waiting = 8, unreadable = 4,
    notSupported = 5, hashing = 1, failing = mapOf(AttemptError.Failed to 1), leftOut = 30,
  )

  private fun told(case: Case) = widgetBackup(Said(case), totals, 77, "the sentence")

  @Test
  fun `counts, of what is backed up and what goes next`() {
    assertEquals(ShelfBackup(2353, 2341, 12, "idle", null, 77), told(Case.Done))
  }

  @Test
  fun `each case its state, and a reason only where backup stopped`() {
    val states = Case.entries.associateWith { told(it)?.let { told -> told.state to (told.reason != null) } }
    assertEquals(null, states[Case.Loading])
    assertEquals(null, states[Case.SignedOut])
    assertEquals(null, states[Case.SessionEnded])
    assertEquals("off" to false, states[Case.Off])
    assertEquals("off" to false, states[Case.NothingChosen])
    assertEquals("running" to false, states[Case.Uploading])
    assertEquals("running" to false, states[Case.Checking])
    assertEquals("paused" to true, states[Case.Unmetered])
    assertEquals("paused" to true, states[Case.Paused])
    assertEquals("idle" to false, states[Case.Queued])
    assertEquals("failed" to true, states[Case.ServerTrouble])
    assertEquals("failed" to true, states[Case.NeedsAttention])
    assertEquals("idle" to false, states[Case.Done])
    assertEquals("idle" to false, states[Case.Looking])
    assertEquals("the reason is the screen's", "the sentence", told(Case.AwayWaiting)?.reason)
  }

  @Test
  fun `nothing counted yet`() {
    val told = widgetBackup(Said(Case.Checking), null, null, "")
    assertEquals(ShelfBackup(0, 0, 0, "running"), told)
    assertNull(told?.lastUploadAt)
  }
}
