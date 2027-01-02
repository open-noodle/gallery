package de.opennoodle.gallery.feature.memories

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** `memory_title_test.dart` (both), `memory_card_text_test.dart`, and the titles of `memory_list_page_test.dart`. */
@RunWith(AndroidJUnit4::class)
class MemoryWordsTest {
  private val today = LocalDate.of(2026, 6, 1)

  private fun words(language: String = "en", zone: String = "UTC"): MemoryWords {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val configuration = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
    return MemoryWords(StringsLoader(context).load(configuration), { today }, { ZoneId.of(zone) })
  }

  private fun rule(rule: String, texts: Map<String, String> = emptyMap(), numbers: Map<String, Int> = emptyMap(), title: String? = null, language: String = "en") =
    words(language).title(memory("m", facts = MemoryFacts(MemoryKind.Rule, rule = rule, title = title, texts = texts, numbers = numbers)))

  private fun birthday(name: String?, year: Int?, taken: Int? = null): String {
    val memory = memory("m", facts = MemoryFacts(MemoryKind.Birthday, year, name))
    return words().title(memory, taken?.let { photo("p", LocalDate.of(it, 9, 28)).details })
  }

  @Test
  fun `so many years ago`() {
    assertEquals("3 years ago", words().title(memory("m", year = 2023)))
    assertEquals("1 year ago", words().title(memory("m", year = 2025)))
    assertEquals("the photo is of no account", "3 years ago", words().title(memory("m", year = 2023), photo("p", LocalDate.of(2015, 1, 1)).details))
    assertEquals("vor 3 Jahren", words("de").title(memory("m", year = 2023)).replaceFirstChar { it.lowercase() })
    assertEquals("Memory", words().title(memory("m", year = null)))
  }

  @Test
  fun `a birthday, and the age on the photo`() {
    assertEquals("Alice's birthday", birthday("Alice", 1990))
    assertEquals("Unknown", birthday(null, 1990))
    assertEquals("Alice's birthday · 1 year old", birthday("Alice", 1990, 1991))
    assertEquals("Alice's birthday · 20 years old", birthday("Alice", 1990, 2010))
    assertEquals("in the year of birth there is no age", "Alice's birthday", birthday("Alice", 1990, 1990))
    assertEquals("Alice's birthday", birthday("Alice", null, 2010))
  }

  @Test
  fun `what a server has made a title of keeps it`() =
    assertEquals("September 2025", rule("month_recap", numbers = mapOf("year" to 2024, "month" to 1), title = "September 2025"))

  @Test
  fun `every rule has its title`() {
    assertEquals("September 2025", rule("month_recap", numbers = mapOf("year" to 2025, "month" to 9, "count" to 12)))
    assertEquals("Autumn 2025", rule("season_recap", mapOf("season" to "autumn"), mapOf("seasonYear" to 2025)))
    assertEquals("Your trip to Paris, France", rule("trip_anniversary", mapOf("placeLabel" to "Paris, France")))
    assertEquals("Recent trip to Paris, France", rule("recent_trip", mapOf("placeLabel" to "Paris, France")))
    assertEquals("Happy birthday, Alice", rule("birthday", mapOf("personName" to "Alice", "variant" to "across_years")))
    assertEquals("Favorite moments from July 2023", rule("favorites_throwback", numbers = mapOf("year" to 2023, "month" to 7)))
    assertEquals("On this day in Rome", rule("on_this_day_place", mapOf("city" to "Rome")))
    assertEquals("Anna & Ben", rule("people_together", mapOf("personAName" to "Anna", "personBName" to "Ben")))
    assertEquals("Video moments from July 2023", rule("video_moments", numbers = mapOf("year" to 2023, "month" to 7)))
    assertEquals("Sunsets from 2023", rule("themed", mapOf("theme" to "sunset"), mapOf("year" to 2023)))
    assertEquals("Times with Anna", rule("person_throwback", mapOf("personName" to "Anna")))
    assertEquals("Anna over the years", rule("person_over_years", mapOf("personName" to "Anna"), mapOf("firstYear" to 2019)))
    assertEquals("Lisbon over the years", rule("place_over_years", mapOf("city" to "Lisbon"), mapOf("firstYear" to 2019)))
    assertEquals("Back in the day: March 2014", rule("back_in_the_day", numbers = mapOf("year" to 2014, "month" to 3)))
    assertEquals("Remember October 3, 2019?", rule("random_day", numbers = mapOf("year" to 2019, "month" to 10, "day" to 3)))
    assertEquals("Remember Porto?", rule("random_place", mapOf("city" to "Porto")))
  }

  @Test
  fun `months are in the language`() {
    assertEquals("September 2025", rule("month_recap", numbers = mapOf("year" to 2025, "month" to 9), language = "de"))
    assertEquals("septembre 2025", rule("month_recap", numbers = mapOf("year" to 2025, "month" to 9), language = "fr"))
    assertEquals("Herbst 2025", rule("season_recap", mapOf("season" to "autumn"), mapOf("seasonYear" to 2025), language = "de"))
  }

  @Test
  fun `what is missing or new is a memory`() {
    assertEquals("Memory", rule("some_future_rule"))
    for (name in listOf("season_recap", "month_recap", "themed", "people_together", "recent_trip")) assertEquals(name, "Memory", rule(name, numbers = mapOf("count" to 20)))
    assertEquals("Memory", rule("season_recap", mapOf("season" to "monsoon"), mapOf("seasonYear" to 2025)))
    assertEquals("Memory", rule("month_recap", numbers = mapOf("year" to 2025, "month" to 13)))
    assertEquals("Memory", rule("random_day", numbers = mapOf("year" to 2019, "month" to 2, "day" to 30)))
    assertEquals("Memory", words().title(memory("m", facts = MemoryFacts(MemoryKind.Other))))
  }

  @Test
  fun `in the list a day is its date, whatever the zone and the language`() {
    val memory = memory("m", day = LocalDate.of(2025, 10, 7))
    assertEquals("October 7, 2025", words(zone = "Pacific/Auckland").titleInList(memory))
    assertEquals("October 7, 2025", words(zone = "Pacific/Pago_Pago").titleInList(memory))
    assertEquals("7. Oktober 2025", words("de").titleInList(memory))
    assertEquals("October 7, 2025", words().subtitle(memory))
    val rule = memory("m", facts = MemoryFacts(MemoryKind.Rule, rule = "month_recap", title = "September 2025"))
    assertEquals("September 2025", words().titleInList(rule))
    assertNull(words().subtitle(rule))
    assertEquals("Alice's birthday", words().titleInList(memory("m", facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice"))))
  }

  @Test
  fun `a photo is of the day it was where it was taken`() {
    val details = photo("p", LocalDate.of(2021, 12, 31)).details
    assertEquals("December 31, 2021", words(zone = "Pacific/Auckland").date(details))
  }
}
