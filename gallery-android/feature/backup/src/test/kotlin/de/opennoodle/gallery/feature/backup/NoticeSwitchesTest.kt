package de.opennoodle.gallery.feature.backup

import org.junit.Assert.assertEquals
import org.junit.Test

/** The two switches of Backup (this device) on the Notifications screen. */
class NoticeSwitchesTest {
  @Test
  fun `backup completed is told where it is wanted, of a run that backed something up, while no screen is up`() {
    val told = buildList {
      for (uploaded in listOf(0, 3)) for (wanted in listOf(false, true)) for (visible in listOf(false, true)) {
        if (tellsCompleted(uploaded, wanted, visible)) add("$uploaded $wanted $visible")
      }
    }
    assertEquals(listOf("3 true false"), told)
  }

  @Test
  fun `backup failed off keeps failures and blocks quiet, and leaves the stale notice to its own switch`() {
    val notices = listOf(BackupNotice.Failed(2, 5), BackupNotice.Blocked(Case.NoPhotoAccess), BackupNotice.Stale(1, 4))
    assertEquals(notices, notices.filter { it.isWanted(true) })
    assertEquals(listOf<BackupNotice>(BackupNotice.Stale(1, 4)), notices.filter { it.isWanted(false) })
  }
}
