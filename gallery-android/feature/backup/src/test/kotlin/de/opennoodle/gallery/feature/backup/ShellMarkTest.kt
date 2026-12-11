package de.opennoodle.gallery.feature.backup

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the account's picture raises, and what the account sheet then says first (iOS `ShellMark.swift`).
 * - Given photos in the server's trash, then the picture shows nothing: the user put them there.
 * - Given a case the picture marks as needing attention or failing, then the sheet has its sentence and a button that says
 *   what fixes it, or "Have a look" where nothing does it here.
 * - Given any other case, then the sheet says nothing first.
 */
@RunWith(AndroidJUnit4::class)
class ShellMarkTest {
  private val strings = StringsLoader(ApplicationProvider.getApplicationContext()).load(AppLocale("en"))
  private val moments = Moments(strings, is24Hour = true)

  @Test
  fun `photos in the server's trash raise nothing`() {
    val (situation, _) = States.getValue("trashed")
    val said = say(situation)
    assertEquals(Case.Trashed, said.case)
    assertNull(mark(said))
    assertNull(strings.trouble(said, moments, situation.now))
  }

  @Test
  fun `what the picture marks the sheet says first, with the way out`() {
    var raised = 0
    for ((name, state) in States) {
      val said = say(state.first)
      val trouble = strings.trouble(said, moments, state.first.now)
      when (mark(said)) {
        Mark.Attention, Mark.Failing -> {
          raised++
          assertNotNull(name, trouble)
          assertEquals(name, strings.sentence(said, moments, state.first.now), trouble!!.text)
          assertEquals(name, said.remedy?.let { strings.get(it.label) } ?: "Have a look", trouble.action)
        }
        else -> assertNull(name, trouble)
      }
    }
    assertEquals("the failed ones need a look", "See why", strings.trouble(say(States.getValue("failed").first), moments, 0)!!.action)
    assert(raised > 5) { "$raised" }
  }
}
