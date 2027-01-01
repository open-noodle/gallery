package de.opennoodle.gallery.feature.backup

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone

/** What people read. */
@RunWith(AndroidJUnit4::class)
class WordsTest {
  private val zone = TimeZone.getDefault()

  @Before
  fun utc() {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  @After
  fun back() = TimeZone.setDefault(zone)

  private fun strings(language: String): Strings = StringsLoader(ApplicationProvider.getApplicationContext()).load(AppLocale(language))

  private fun Strings.read(situation: Situation): String {
    val moments = Moments(this, is24Hour = true)
    val said = say(situation)
    return listOfNotNull(sentence(said, moments, situation.now), detail(said, moments, situation.now, situation.background.carriesOn)).joinToString(" | ")
  }

  @Test
  fun `every state in English`() {
    val expected = javaClass.getResource("/said.txt")!!.readText().trim().lines()
    assertEquals(expected.joinToString("\n"), States.entries.joinToString("\n") { (name, state) -> "$name: ${strings("en").read(state.first)}" })
  }

  /** A sentence nobody translated would be English in the middle of another language, a message that cannot be read a question mark. */
  @Test
  fun `every state in the twelve languages`() {
    val english = strings("en")
    for (language in listOf("de", "fr", "it", "nl", "pl", "es", "pt", "pt-BR", "ru", "hu", "zh-Hans", "zh-Hant")) {
      val strings = strings(language)
      for ((name, state) in States) {
        val text = strings.read(state.first)
        if (name == "loading") continue
        assertFalse("$language $name: $text", text.isBlank() || '?' in text || '{' in text)
        assertTrue("$language $name is not translated: $text", text != english.read(state.first))
      }
    }
  }

  @Test
  fun `moments are said as people say them`() {
    val moments = Moments(strings("en"), is24Hour = true)
    fun past(minutes: Long) = moments.past(NOW - minutes * 60_000, NOW)
    assertEquals("just now", past(0))
    assertEquals("just now", past(-5))
    assertEquals("1 minute ago", past(1))
    assertEquals("59 minutes ago", past(59))
    assertEquals("15:00", past(60))
    assertEquals("Sunday 16:00", past(24 * 60).replace(",", "").replace(" at", ""))
    assertEquals("November 25", past(6 * 24 * 60))
    assertEquals("Thursday", moments.weekday(NOW - 4 * DAY, NOW))
    assertEquals("November 1, 2024", moments.day(NOW - 395 * DAY, NOW))
    assertEquals("3:00 PM", Moments(strings("en"), is24Hour = false).past(NOW - 3_600_000, NOW).replace(' ', ' '))
    assertEquals("vor 4 Minuten", Moments(strings("de"), is24Hour = true).past(NOW - 240_000, NOW))
  }
}
