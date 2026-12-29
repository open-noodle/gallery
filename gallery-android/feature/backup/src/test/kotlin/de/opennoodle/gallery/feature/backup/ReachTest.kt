package de.opennoodle.gallery.feature.backup

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The line that says how far back the backup is: when it is there, and that it claims nothing of other photos (iOS `ReachTests.swift`). */
@RunWith(AndroidJUnit4::class)
class ReachTest {
  private fun line(s: Situation, at: Long? = NOVEMBER, waits: Boolean = false) =
    s.copy(status = s.status?.copy(newestLeft = at, newestLeftWaits = waits)).let { reach(say(it), it.status) }

  @Test
  fun `it is there only while photos are left that go by themselves`() {
    val working = setOf(Case.Uploading, Case.Preparing)
    val next = setOf(
      Case.NeedsLocation, Case.DeviceFull, Case.LocalNetwork, Case.NewNetwork, Case.AwayWaiting, Case.AwaySince, Case.ServerTrouble, Case.QuotaFull, Case.Paused,
      Case.Unmetered, Case.PartUnmetered, Case.Charger, Case.Battery, Case.Stale, Case.Queued,
    )
    val seen = HashSet<Case>()
    for ((name, state) in States) {
      val case = say(state.first).case
      seen += case
      assertEquals(name, if (case in working) Reach.Working(NOVEMBER) else if (case in next) Reach.Next(NOVEMBER) else null, line(state.first))
    }
    assertEquals(emptySet<Case>(), (working + next) - seen)
  }

  /** The page still holds the last photo, or the run is not over: a video that waits for Wi-Fi is not what it works through. */
  @Test
  fun `where only what waits is left it is next`() {
    for (totals in listOf(totals(ready = 2), totals(hashing = 2))) for (uploading in listOf(0, 1)) for (running in listOf(false, true)) {
      val s = situation(totals, videos = GlobalReason.NoUnmeteredNetwork, uploading = uploading, running = running)
      assertEquals("$totals $uploading $running", Reach.Next(NOVEMBER), line(s, waits = true))
    }
  }

  @Test
  fun `with nothing left, or a photo without a date, there is no line`() {
    val s = situation(totals(ready = 2), uploading = 1)
    assertNull(line(s, at = null))
    assertNull(line(s, at = 0))
  }

  @Test
  fun `the words`() {
    fun words(language: String, reach: Reach) =
      StringsLoader(ApplicationProvider.getApplicationContext()).load(AppLocale(language)).let { it.reach(reach, Moments(it, is24Hour = true)) }
    assertEquals("Working through November 2025", words("en", Reach.Working(NOVEMBER)))
    assertEquals("Next up: November 2025", words("en", Reach.Next(NOVEMBER)))
    assertEquals("Gerade dran: November 2025", words("de", Reach.Working(NOVEMBER)))
    // Months stand by themselves there, not as in a date.
    assertEquals("Teraz: listopad 2025", words("pl", Reach.Working(NOVEMBER)))
    assertEquals("Сейчас: ноябрь 2025", words("ru", Reach.Working(NOVEMBER)).take(19))
  }
}
