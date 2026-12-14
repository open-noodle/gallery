package de.opennoodle.gallery.feature.notifications

import de.opennoodle.gallery.core.backup.NotificationAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class TurningOnTest {
  @Test
  fun `asked once, where Android lets us, after the first backup or the first memory`() {
    val asks = buildList {
      for (access in NotificationAccess.entries) for (asked in listOf(false, true)) for (backedUp in listOf(false, true)) for (memory in listOf(false, true)) {
        if (TurningOn.askNow(access, asked, backedUp, memory)) add("$access $backedUp $memory")
      }
    }
    assertEquals(listOf("CanAsk false true", "CanAsk true false", "CanAsk true true"), asks)
  }

  @Test
  fun `the card shows once, to whom notifications are allowed, where the server has them and the phone is not lent`() {
    val shows = buildList {
      for (capable in listOf(false, true)) for (access in NotificationAccess.entries) for (seen in listOf(false, true)) for (readOnly in listOf(false, true)) {
        if (TurningOn.showCard(capable, access, seen, readOnly)) add("$capable $access $seen $readOnly")
      }
    }
    assertEquals(listOf("true Granted false false"), shows)
  }
}
