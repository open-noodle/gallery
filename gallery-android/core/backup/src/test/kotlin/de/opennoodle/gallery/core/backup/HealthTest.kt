package de.opennoodle.gallery.core.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class HealthTest {
  @Test
  fun `the standby buckets as Android numbers them`() {
    assertEquals(
      listOf(StandbyBucket.Active, StandbyBucket.Active, StandbyBucket.WorkingSet, StandbyBucket.Frequent, StandbyBucket.Rare, StandbyBucket.Restricted, StandbyBucket.Never),
      listOf(5, 10, 20, 30, 40, 45, 50).map(StandbyBucket::of),
    )
    assertEquals(listOf(StandbyBucket.Unknown, StandbyBucket.Unknown), listOf(0, 60).map(StandbyBucket::of))
  }

  /** Every combination. */
  @Test
  fun `notifications are asked for where Android still asks, and otherwise only its settings help`() {
    for (sdk in listOf(30, 32, 33, 36)) for (enabled in BOTH) for (granted in BOTH) for (asked in BOTH) for (mayExplain in BOTH) {
      val expected = when {
        sdk < 33 -> if (enabled) NotificationAccess.Granted else NotificationAccess.OnlyInSettings
        granted -> if (enabled) NotificationAccess.Granted else NotificationAccess.OnlyInSettings
        asked && !mayExplain -> NotificationAccess.OnlyInSettings
        else -> NotificationAccess.CanAsk
      }
      assertEquals("$sdk $enabled $granted $asked $mayExplain", expected, notificationAccess(sdk, enabled, granted, asked, mayExplain))
    }
  }

  @Test
  fun `the local network is asked for on Android 17, by an app that targets it, for a server that is there`() {
    for (sdk in 30..38) for (target in 36..38) for (local in BOTH) {
      assertEquals(sdk >= 37 && target >= 37 && local, needsLocalNetworkPermission(sdk, target, local))
    }
  }

  @Test
  fun `progress never runs backwards beyond what there was, and says nothing while nobody knows`() {
    val counter = ProgressCounter()
    assertEquals(ProgressCounter.Progress(null, 0), counter.of(null))
    assertEquals(listOf(0, 25, 100), listOf(8, 6, 0).map { counter.of(it).percent })
    assertEquals("photos were added", ProgressCounter.Progress(20, 0), counter.of(20))
    assertEquals(50, counter.of(10).percent)
    assertEquals(ProgressCounter.Progress(0, 0), ProgressCounter().of(0))
    assertEquals(99, ProgressCounter().run { of(Int.MAX_VALUE); of(1).percent })
  }

  private companion object {
    val BOTH = listOf(false, true)
  }
}
