package de.opennoodle.gallery.app

import de.opennoodle.gallery.app.background.AndroidJobs
import de.opennoodle.gallery.core.backup.RunKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidJobsTest {
  /** A number that moves leaves the job of an older version running beside the new one. */
  @Test
  fun `the jobs' numbers are those that shipped, and none of WorkManager's, which has the widgets`() {
    val kinds = RunKind.entries - RunKind.Service
    assertEquals(
      mapOf(RunKind.Upload to 9_001, RunKind.Transfer to 9_002, RunKind.NewPhotos to 9_003, RunKind.Periodic to 9_004, RunKind.Charging to 9_005),
      kinds.associateWith(AndroidJobs::idOf),
    )
    for (kind in kinds) {
      assertEquals(kind, AndroidJobs.kindOf(AndroidJobs.idOf(kind)))
      assertTrue(AndroidJobs.idOf(kind) !in 100_000..199_999)
    }
    assertNull(AndroidJobs.kindOf(100_001))
  }
}
