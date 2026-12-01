package de.opennoodle.gallery.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What ended it, and whether the triggers were gone. */
class RunsTest {
  private val armed = Watch(armedAt = 100, lookedAt = 200)

  /** As recorded on Android 11, 14 and 16 (the spike's raw logs), and by `am force-stop`. */
  @Test
  fun `why a process ended, in Android's words`() {
    fun of(reason: Int, text: String) = ExitReason.of(reason, text)
    assertEquals(ExitReason.TaskManager, of(10, "[STOP APP] fully stop de.opennoodle.gallery/0 by user request"))
    assertEquals(ExitReason.Other, of(10, "stop de.opennoodle.gallery due to installPackageLI"))
    assertEquals(ExitReason.Other, of(16, "stop de.opennoodle.gallery due to installPackageLI"))
    assertEquals(ExitReason.ForceStop, of(10, "stop de.opennoodle.gallery due to from pid 1234"))
    assertEquals(ExitReason.ForceStop, of(10, "[FORCE STOP] stop de.opennoodle.gallery due to from pid 1234"))
    assertEquals(ExitReason.ForceStop, of(10, "fully stop de.opennoodle.gallery/0 by user request"))
    assertEquals(ExitReason.Other, of(8, "permissions revoked"))
    assertEquals(ExitReason.Other, of(10, ""))
    assertEquals(ExitReason.LowMemory, of(3, ""))
    assertEquals(listOf(ExitReason.Crash, ExitReason.Crash, ExitReason.NotResponding, ExitReason.Crash), listOf(4, 5, 6, 7).map { of(it, "") })
  }

  @Test
  fun `the triggers were gone only when Android has none that survive a reboot`() {
    val stop = Exit(300, ExitReason.ForceStop, "")
    assertNull("never armed", interruption(Watch(), hasPersisted = false, listOf(stop), null))
    assertNull("still there", interruption(armed, hasPersisted = true, listOf(stop), null))
    assertEquals(Interruption(300, InterruptedBy.ForceStop), interruption(armed, hasPersisted = false, listOf(stop), 250))
    assertEquals(Interruption(250, InterruptedBy.Unknown), interruption(armed, hasPersisted = false, emptyList(), 250))
    assertEquals(Interruption(100, InterruptedBy.Unknown), interruption(armed, hasPersisted = false, emptyList(), null))
    assertEquals("one that was looked at before", Interruption(250, InterruptedBy.Unknown), interruption(armed, hasPersisted = false, listOf(Exit(200, ExitReason.ForceStop, "")), 250))
    val others = listOf(Exit(400, ExitReason.TaskManager, ""), Exit(390, ExitReason.Crash, ""))
    assertEquals(Interruption(300, InterruptedBy.ForceStop), interruption(armed, hasPersisted = false, others + stop, 250))
  }
}
