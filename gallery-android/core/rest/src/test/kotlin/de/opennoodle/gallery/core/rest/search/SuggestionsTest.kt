package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** `search_suggestion_matcher_test.dart`: from the options recorded for Kyoto, decoded as the app decodes them. */
class SuggestionsTest {
  private val matcher = SuggestionMatcher(smartSearch = true)

  private fun recorded(prefix: String): Options {
    val dir = File(System.getProperty("gallery.contracts.dir"), "search_contract")
    return listOf("availability", "total", "time", "people", "tags", "places", "cameras", "ratings", "mediaTypes").fold(Options()) { options, part ->
      val body = Json.parseToJsonElement(File(dir, "dimension-$prefix-$part.json").readText()).jsonObject.getValue("response").jsonObject.getValue("body").jsonObject
      options.merge(LiveSearchServer.optionsPart(body))
    }
  }

  private val kyoto = recorded("photos-kyoto")

  @Test
  fun `@a offers only the matching people of Kyoto, and nothing else`() {
    val result = matcher.match("@a", kyoto)
    assertEquals(listOf("Anna"), result.people.map { it.person.name })
    assertTrue(result.people.single().person.filterId.startsWith("person:"))
    assertTrue(result.tags.isEmpty() && result.places.isEmpty() && result.dates.isEmpty())
    assertNull(result.smart)
  }

  @Test
  fun `@ alone gives the top people, # alone the top tags`() {
    assertEquals(listOf("Anna", "Ben"), matcher.match("@", kyoto).people.map { it.person.name })
    assertEquals(listOf("beach", "food"), matcher.match("#", kyoto).tags.map { it.tag.value })
    assertNull(matcher.match("#", kyoto).smart)
  }

  @Test
  fun `places match cities across countries, and countries by their name, ignoring accents`() {
    assertEquals(listOf(Suggestion.Place("Portugal", "Lisbon", 1)), matcher.match("lis", kyoto).places.map { it.copy(count = 1) })
    assertNull(matcher.match("portu", kyoto).places.first().city)
    assertEquals(listOf("Lisbon"), matcher.match("LÍS", kyoto).places.map { it.city })
  }

  @Test
  fun `digits are years, 20s and 2020s the decade, two letters a month`() {
    val photos = recorded("photos")
    assertEquals(listOf(DateFilter.Year(2024), DateFilter.Year(2023)), matcher.match("20", photos).dates.map { it.date })
    assertEquals(listOf(DateFilter.Year(2024)), matcher.match("20", kyoto).dates.map { it.date })
    assertTrue(matcher.match("2023", kyoto).dates.isEmpty())
    for (text in listOf("2020s", "20s")) assertEquals(listOf(Suggestion.Date(DateFilter.Decade(2020), 5)), matcher.match(text, kyoto).dates)
    assertTrue(matcher.match("1990s", kyoto).dates.isEmpty())
    val months = Options(months = listOf(MonthCount(2024, 6, 2), MonthCount(2024, 7, 2), MonthCount(2023, 6, 1), MonthCount(2021, 6, 4), MonthCount(2019, 6, 9)))
    assertEquals(listOf(DateFilter.Month(2024, 6), DateFilter.Month(2023, 6), DateFilter.Month(2021, 6)), matcher.match("June", months).dates.map { it.date })
    assertTrue(matcher.match("j", months).dates.isEmpty())
    val german = SuggestionMatcher(listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"))
    assertEquals(listOf(DateFilter.Month(2024, 3)), german.match("mär", Options(months = listOf(MonthCount(2024, 3, 1)))).dates.map { it.date })
  }

  @Test
  fun `quick ranges from three letters of their name`() {
    val named = SuggestionMatcher(quick = mapOf(QuickRange.Today to "Today", QuickRange.ThisWeek to "This week"))
    assertEquals(listOf(DateFilter.Quick(QuickRange.ThisWeek)), named.match("this w", Options()).dates.map { it.date })
    assertTrue(named.match("to", Options()).dates.isEmpty())
  }

  @Test
  fun `plain text offers the look-alike first where the server has smart search, and words where it is asked for`() {
    assertEquals("beach", matcher.match("beach", kyoto).smart?.text)
    assertEquals(Suggestion.Smart("zzz nothing"), matcher.match("zzz nothing", kyoto).all.first())
    assertNull(matcher.match("@be", kyoto).smart)
    assertTrue(matcher.match("   ", kyoto).isEmpty)
    val plain = SuggestionMatcher(smartSearch = false, ocr = false)
    assertNull(plain.match("menu", kyoto).smart)
    assertEquals(listOf(WordsIn.FileName, WordsIn.Description), plain.match("menu", kyoto).words.map { it.where })
    assertEquals("a query rests file name and description", listOf(WordsIn.Photo), matcher.match("menu", kyoto, query = true).words.map { it.where })
  }

  @Test
  fun `three of each at most, ranked by the fuzzy rule, then by count`() {
    val result = matcher.match("be", kyoto)
    assertEquals(listOf("Ben"), result.people.map { it.person.name })
    assertEquals(listOf("beach"), result.tags.map { it.tag.value })
    assertEquals(listOf("Berlin"), result.places.map { it.city })
    // Android search spec 6.1, D9: a word's start, never inside a word ("Ole"); equals by count, then as listed.
    val ranked = SuggestionMatcher.rank(listOf("Ann Lee" to 1, "Leon" to 1, "Ole" to 9, "Leah" to 5), "le", { listOf(it.first) }, { it.second })
    assertEquals(listOf("Leah", "Ann Lee", "Leon"), ranked.map { it.first })
    // A typo from three letters, and the whole name above its start.
    assertEquals(listOf("Lisbon"), SuggestionMatcher.rank(listOf("Lisbon", "Kyoto"), "lisbn", { listOf(it) }, { null }))
    assertEquals(listOf("Anna", "Annabel"), SuggestionMatcher.rank(listOf("Annabel" to 9, "Anna" to 2), "anna", { listOf(it.first) }, { it.second }).map { it.first })
  }

  @Test
  fun `a list on its way is loading, a failed one failed, and stock Immich neither`() {
    val empty = Options()
    assertTrue(matcher.match("@", empty).loading)
    assertTrue(matcher.match("an", empty).loading)
    assertEquals("an", matcher.match("an", empty).smart?.text)
    assertFalse(matcher.match("@zzz", Options(people = emptyList())).loading)
    assertTrue(matcher.match("#zzz", Options(people = emptyList())).loading)
    val failed = Options().withError(AppException(AppError.Unreachable), listOf(SearchDimension.People))
    assertTrue(matcher.match("@", failed).failed)
    assertFalse(matcher.match("@", failed).loading)
    assertFalse(matcher.match("#", failed).failed)
    assertFalse(matcher.match("@", Options.Unsupported).loading)
    assertFalse(matcher.match("@", kyoto).loading)
  }
}
