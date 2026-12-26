package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.backup.GlobalReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sentence is true. */
class SayTest {
  private fun case(situation: Situation) = say(situation).case

  /** Case by case, what the prototype's twenty states and the engine's own are about. */
  @Test
  fun `the sentence of every situation`() {
    assertEquals(
      mapOf(
        "loading" to Case.Loading, "not-set-up" to Case.NotSetUp, "off" to Case.Off, "off-done" to Case.Off, "off-unknown" to Case.Off,
        "no-photo-access" to Case.NoPhotoAccess, "needs-location" to Case.NeedsLocation, "nothing-chosen" to Case.NothingChosen, "device-full" to Case.DeviceFull,
        "local-network" to Case.LocalNetwork, "new-network" to Case.NewNetwork, "offline" to Case.Away, "offline-waiting" to Case.AwayWaiting,
        "offline-done" to Case.AwayDone, "server-away" to Case.AwaySince, "wrong-server" to Case.WrongServer, "cannot-read" to Case.CannotRead,
        "checking" to Case.Checking, "looking" to Case.Looking, "index-failed" to Case.IndexFailed, "server-trouble" to Case.ServerTrouble, "quota" to Case.QuotaFull,
        "unmetered" to Case.Unmetered, "videos-unmetered" to Case.PartUnmetered, "battery" to Case.Battery, "charger" to Case.Charger, "paused" to Case.Paused, "stale" to Case.Stale, "uploading" to Case.Uploading,
        "preparing" to Case.Preparing, "queued" to Case.Queued, "unread" to Case.Unread, "confirming" to Case.Confirming, "failed" to Case.Failed,
        "one-failed" to Case.Failed, "attention" to Case.NeedsAttention, "trashed" to Case.Trashed, "empty" to Case.Empty, "only-picked" to Case.OnlyPicked,
        "some" to Case.Some, "kept" to Case.Kept, "done" to Case.Done, "done-one" to Case.Done, "held-part" to Case.Done, "card-out" to Case.Some, "interrupted" to Case.Uploading,
        "background-limits" to Case.Done, "signed-out" to Case.SignedOut, "session-ended" to Case.SessionEnded,
      ),
      States.mapValues { case(it.value.first) },
    )
  }

  @Test
  fun `every case can be seen`() {
    assertEquals(emptySet<Case>(), Case.entries.toSet() - States.values.mapTo(HashSet()) { case(it.first) })
  }

  /** The table: nothing is said to be backed up that is not, in any of the situations there can be. */
  @Test
  fun `success is only said when nothing is pending, whatever else is the case`() {
    val successes = HashSet<Case>()
    var checked = 0
    for (situation in everySituation()) {
      checked++
      val said = say(situation)
      val status = situation.status!!
      val totals = status.totals!!
      val where = "$said of $situation"
      if (said.case.isSuccess || said.tone == Tone.Good || mark(said) == Mark.Done && said.case != Case.Empty) {
        successes += said.case
        assertEquals(where, 0, totals.waiting + totals.confirming + totals.unreadable + totals.needsAttention + totals.inServerTrash)
        assertTrue(where, totals.backedUp + totals.keptAsDuplicate > 0)
        assertTrue(where, phoneIsKnown(situation.index))
      }
      if (said.case == Case.Done || said.case == Case.AwayDone) {
        assertEquals(where, totals.total, totals.backedUp)
        assertFalse(where, status.onlyPicked)
        assertEquals(where, 0, totals.leftOut + totals.keptOff + totals.shared)
      }
      // Those that are kept as other copies are not counted as backed up.
      if (said.case in setOf(Case.Some, Case.OnlyPicked, Case.Done, Case.AwayDone)) assertEquals(where, totals.backedUp, said.count)
      if (status.onlyPicked) assertFalse(where, said.case in setOf(Case.Done, Case.AwayDone, Case.Some))
      // A number that is said is a number of something.
      if (said.case !in setOf(Case.Empty, Case.Away, Case.Off) && said.known) assertTrue(where, said.count > 0 || said.case in NoCount)
      assertTrue(where, said.count <= totals.total + totals.leftOut + totals.keptOff + totals.shared)
      // The ring is full only with success.
      if (said.progress == 1f) assertEquals(where, 0, totals.pending + totals.unreadable)
    }
    assertEquals(setOf(Case.AwayDone, Case.OnlyPicked, Case.Some, Case.Kept, Case.Done), successes)
    assertTrue("$checked", checked > 50_000)
  }

  private companion object {
    /** Their words do not depend on how many wait. */
    val NoCount = setOf(
      Case.NeedsLocation, Case.DeviceFull, Case.LocalNetwork, Case.NewNetwork, Case.WrongServer, Case.CannotRead, Case.Looking, Case.IndexFailed,
    )
  }

  @Test
  fun `what is in the way of everything is said, whatever there is`() {
    for (reason in listOf(GlobalReason.NoPhotoAccess, GlobalReason.NeedsLocation, GlobalReason.DeviceFull, GlobalReason.CannotReadServer, GlobalReason.NotThisServer)) {
      assertEquals(case(situation(totals(), reason)), case(situation(totals(1, ready = 3, confirming = 1), reason)))
      assertFalse(case(situation(totals(), reason)).isSuccess)
    }
  }

  @Test
  fun `what is only in the way of uploads is in nobody's way when there are none`() {
    for (reason in listOf(GlobalReason.ServerTrouble, GlobalReason.QuotaFull, GlobalReason.NoUnmeteredNetwork, GlobalReason.BatteryLow, GlobalReason.NotCharging, GlobalReason.Paused)) {
      assertEquals(Case.Done, case(situation(totals(), reason)))
      assertEquals(Case.Failed, case(situation(totals(failing = 2), reason)))
      assertEquals(3, say(situation(totals(failing = 2, ready = 1, hashing = 2), reason)).count)
    }
  }

  @Test
  fun `being off comes before what is in the way, and never set up before being off`() {
    val never = listOf(album("Camera", 10))
    assertEquals(Case.NotSetUp, case(situation(null, GlobalReason.Off, albums = never)))
    assertEquals(Case.Off, case(situation(null, GlobalReason.Off)))
    assertEquals(Case.NothingChosen, case(situation(totals(0), GlobalReason.ServerUnreachable, albums = never)))
    assertEquals("permission first", Case.NoPhotoAccess, case(situation(null, GlobalReason.NoPhotoAccess, albums = emptyList())))
    assertEquals(Case.NothingChosen, case(situation(totals(0), albums = listOf(album("Camera", 10, AlbumSelection.Excluded)))))
  }

  @Test
  fun `without the server it says how it was, and since when there is none`() {
    val done = say(situation(totals(), GlobalReason.Offline, checkedAt = NOW - 6 * DAY))
    assertEquals(Case.AwayDone to NOW - 6 * DAY, done.case to done.since)
    assertEquals(Case.AwayWaiting, case(situation(totals(ready = 1), GlobalReason.Offline, checkedAt = NOW - DAY + 1)))
    val since = say(situation(totals(ready = 1), GlobalReason.ServerUnreachable, checkedAt = NOW - DAY))
    assertEquals(listOf(Case.AwaySince, NOW - DAY, 1), listOf(since.case, since.since, since.count))
    // Nothing is claimed of a phone that was not looked at, or of photos that are not there as they are here.
    assertEquals(Case.Away, case(situation(totals(), GlobalReason.Offline, indexed = false)))
    assertEquals(Case.Away, case(situation(null, GlobalReason.Offline, checkedAt = null)))
    for (left in listOf(totals(kept = 1), totals(trashed = 1), totals(attention = 1), totals(leftOut = 1))) assertEquals(Case.Away, case(situation(left, GlobalReason.Offline)))
    assertEquals(Case.AwayWaiting, case(situation(totals(unreadable = 1), GlobalReason.Offline)))
  }

  @Test
  fun `what was kept off the server is not said to be backed up, and is said to be kept off`() {
    val said = say(situation(totals(keptOff = 2)))
    assertEquals(Case.Some to 2, said.case to said.keptOff)
    assertEquals(Case.Away, case(situation(totals(keptOff = 1), GlobalReason.Offline)))
  }

  @Test
  fun `what others share is not said to be backed up, and is said to be shared`() {
    val said = say(situation(totals(shared = 2)))
    assertEquals(Case.Some to 2, said.case to said.shared)
    assertEquals(Case.Away, case(situation(totals(shared = 1), GlobalReason.Offline)))
    assertEquals("none is the user's own", Case.Empty to 2, say(situation(totals(0, shared = 2))).let { it.case to it.shared })
  }

  @Test
  fun `what has been waiting for days says so, with the reason`() {
    val stale = say(situation(totals(ready = 5), GlobalReason.NoUnmeteredNetwork, goodAt = NOW - STALE_AFTER))
    assertEquals(listOf(Case.Stale, Case.Unmetered, NOW - STALE_AFTER, 5), listOf(stale.case, stale.cause, stale.since, stale.count))
    assertEquals(Case.Unmetered, case(situation(totals(ready = 5), GlobalReason.NoUnmeteredNetwork, goodAt = NOW - STALE_AFTER + 1)))
    assertEquals(Case.Stale, case(situation(totals(ready = 5), goodAt = NOW - STALE_AFTER)))
    assertEquals("it goes on now", Case.Uploading, case(situation(totals(ready = 5), uploading = 1, goodAt = NOW - 9 * DAY)))
    assertEquals(Case.Done, case(situation(totals(), goodAt = NOW - 9 * DAY)))
    assertEquals("never whole: from when it was turned on", Case.Stale, case(situation(totals(ready = 5), armedAt = NOW - STALE_AFTER)))
  }

  @Test
  fun `videos that may not go are not on their way`() {
    fun part(running: Boolean, left: Boolean) = case(situation(totals(ready = 2), videos = GlobalReason.NoUnmeteredNetwork, running = running, leftForNow = left))
    assertEquals(Case.PartUnmetered, part(running = false, left = true))
    assertEquals(Case.Uploading, part(running = true, left = true))
    assertEquals("it has not looked yet", Case.Queued, part(running = false, left = false))
    assertEquals(Case.PartUnmetered, case(situation(totals(ready = 2), photos = GlobalReason.NoUnmeteredNetwork, leftForNow = true)))
  }

  @Test
  fun `a phone that cannot be read is no reason to say that all is well`() {
    assertEquals(Case.Looking, case(situation(totals(), indexed = false)))
    assertEquals(Case.IndexFailed, case(situation(totals(), phase = IndexPhase.Failed(mapOf("*" to "no")))))
  }

  @Test
  fun `the ring follows what is on the server and on its way`() {
    assertEquals(.5f, totals(50, ready = 50).progress(0.0))
    assertEquals(.51f, totals(50, ready = 50).progress(1.0)!!, .0001f)
    assertEquals("no more than waits", 1f, totals(50).progress(7.0))
    assertEquals(.9f, totals(80, kept = 10, trashed = 10).progress(0.0)!!, .0001f)
    assertNull(totals(0).progress(0.0))
  }

  @Test
  fun `the picture never has a check while anything is pending`() {
    for (situation in everySituation()) {
      val totals = situation.status!!.totals!!
      if (totals.pending + totals.unreadable > 0) assertNotEquals(Mark.Done, mark(say(situation)))
    }
    assertEquals(Mark.Working(.25f), mark(say(situation(totals(1, ready = 3), running = true))))
    assertNull(mark(say(Situation.Unknown)))
  }
}
