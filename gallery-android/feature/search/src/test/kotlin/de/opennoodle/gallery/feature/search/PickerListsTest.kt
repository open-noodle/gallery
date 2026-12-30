package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.CountryOption
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.WidgetOption
import de.opennoodle.gallery.core.rest.search.WidgetText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.time.LocalDate

/** What the pickers list, from loaded options (iOS `SearchSheets`, `SearchPickerFlowTests`). */
class PickerListsTest {
  private fun person(name: String, count: Int? = 1, pet: Boolean? = false, id: String = name.lowercase()) =
    PersonOption("person:$id", name, count, profileId = id, profileType = "user-person", isPet = pet)

  private val people = listOf(person("Hanna", 20), person("Annabel", 9), person("Anna", 2), person("", 7, id = "x"), person("Rex", 4, pet = true))

  private fun choices(
    filters: Filters = Filters(), fixed: PersonPick? = null, recent: List<String> = emptyList(), byName: Boolean = false,
    type: PeopleFilter = PeopleFilter.All, typed: String = "", options: List<PersonOption>? = people,
  ) = PeopleChoices(options, filters, fixed, recent, byName, type, typed)

  @Test fun `given nothing chosen, the people come in the server's order`() {
    assertEquals(listOf("Hanna", "Annabel", "Anna", "", "Rex"), choices().matches.map { it.name })
  }

  @Test fun `given the sort by name, named people are folded and sorted, those without a name last`() {
    val list = choices(byName = true, options = people + person("Émile", 1))
    assertEquals(listOf("Anna", "Annabel", "Émile", "Hanna", "Rex", ""), list.matches.map { it.name })
  }

  @Test fun `given a name typed, the best matches win over the chosen sort and the Recent row hides`() {
    val list = choices(typed = "anna", byName = true, recent = listOf("hanna"))
    // Hanna is one letter off: last, as the fuzzy order has it.
    assertEquals(listOf("Anna", "Annabel", "Hanna"), list.matches.map { it.name })
    assertTrue(list.recent.isEmpty())
  }

  @Test fun `given chosen people and the page's own, they are taken out of the others and the page's comes first`() {
    val fixed = PersonPick("person:rex", "Rex", "rex")
    val list = choices(filters = Filters(people = listOf(PersonPick("person:anna", "Anna", "anna"))), fixed = fixed)
    assertEquals(listOf("Rex", "Anna"), list.chosen.map { it.name })
    assertEquals(listOf("Anna"), list.selected.map { it.name })
    assertEquals(listOf("Hanna", "Annabel", ""), list.matches.map { it.name })
  }

  @Test fun `the Recent row is at most seven of the most recently updated that the filters leave`() {
    val many = (1..10).map { person("P$it", it) }
    val recent = (10 downTo 1).map { "p$it" }
    assertEquals((10 downTo 4).map { "P$it" }, choices(recent = recent, options = many).recent.map { it.name })
    // One chosen is not offered again, and one the filters left out is not there.
    val chosen = Filters(people = listOf(PersonPick("person:p10", "P10", "p10")))
    assertEquals((9 downTo 3).map { "P$it" }, choices(filters = chosen, recent = recent, options = many).recent.map { it.name })
  }

  @Test fun `the most recently updated are newest first, those never updated left out`() {
    assertEquals(listOf("b", "c", "a"), PeopleChoices.recentIds(listOf("a" to 1L, "b" to 5L, "x" to null, "c" to 5L)))
  }

  @Test fun `the segment shows only where the server tells pets apart and a pet is there, or it is not All`() {
    assertTrue(choices().showsType)
    assertFalse(choices(options = people.filter { it.isPet != true }).showsType)
    assertTrue(choices(options = people.filter { it.isPet != true }, type = PeopleFilter.People).showsType)
    // A server that does not say lists everybody whatever the segment.
    val untold = people.map { it.copy(isPet = null) }
    assertFalse(choices(options = untold, type = PeopleFilter.Pets).showsType)
    assertEquals(5, choices(options = untold, type = PeopleFilter.Pets).matches.size)
    assertEquals(listOf("Rex"), choices(type = PeopleFilter.Pets).matches.map { it.name })
  }

  @Test fun `people on their way load`() {
    assertTrue(choices(options = null).isLoading)
  }

  private val countries = listOf(
    CountryOption("Japan", 30, listOf(CityOption("Tokyo", 20), CityOption("Kyoto", 10))),
    CountryOption("Portugal", 12, listOf(CityOption("Lisbon", 12))),
    CountryOption("Kyrgyzstan", 1, emptyList()),
  )

  @Test fun `given a city typed, its country opens at the cities that match`() {
    val list = PlacesChoices(countries, null, emptySet(), byName = false, typed = "kyo")
    // Kyrgyzstan is one letter off "kyo".
    assertEquals(listOf("Japan", "Kyrgyzstan"), list.rows.map { it.country.country })
    assertTrue(list.rows[0].isOpen)
    assertEquals(listOf("Kyoto"), list.rows[0].cities.map { it.city })
  }

  @Test fun `the pickers match as typing does, forgiving a typo`() {
    val list = PlacesChoices(countries, null, emptySet(), byName = false, typed = "kyto")
    assertEquals("kyto opens Japan at Kyoto", listOf("Kyoto"), list.rows.single().cities.map { it.city })
    assertEquals(listOf("Ben"), choices(typed = "ebn", options = listOf(person("Ben", 3), person("Hanna", 20))).matches.map { it.name })
    assertEquals(listOf("Anna", "Annabel", "Hanna"), choices(typed = "anna").matches.map { it.name })
  }

  @Test fun `given a country typed, it stays shut with every city`() {
    val list = PlacesChoices(countries, null, emptySet(), byName = false, typed = "port")
    assertEquals(listOf("Portugal"), list.rows.map { it.country.country })
    assertFalse(list.rows[0].isOpen)
  }

  @Test fun `nothing typed lists every country, a chosen city's opened, by name when asked`() {
    val place = PlacePick("Japan", city = "Kyoto")
    val list = PlacesChoices(countries, place, PlacesChoices.initiallyOpen(place), byName = true, typed = "")
    assertEquals(listOf("Japan", "Kyrgyzstan", "Portugal"), list.rows.map { it.country.country })
    assertTrue(list.rows[0].isOpen)
    assertEquals(listOf("Kyoto", "Tokyo"), list.rows[0].cities.map { it.city })
    assertFalse(list.rows[0].isSelected)
    assertFalse(list.rows[1].canOpen)
  }

  @Test fun `given another language, a country is listed, sorted and found by its name there, and still by the stored one`() {
    val hungarian = Locale.forLanguageTag("hu")
    val europe = listOf(CountryOption("Austria", 3), CountryOption("Germany", 2), CountryOption("Hungary", 1))
    fun rows(typed: String) = PlacesChoices(europe, PlacePick("Germany"), emptySet(), byName = true, typed = typed, locale = hungarian).rows
    assertEquals(listOf("Ausztria", "Magyarország", "Németország"), rows("").map { it.name })
    assertEquals("Germany", rows("nemetorszag").single().country.country)
    assertEquals("Németország", rows("germany").single().name)
    assertTrue(rows("germany").single().isSelected)
  }

  @Test fun `tapping the chosen place clears it, another replaces it`() {
    val kyoto = PlacePick("Japan", city = "Kyoto")
    assertEquals(null, PlacesChoices.toggled(kyoto, kyoto))
    assertEquals(PlacePick("Japan"), PlacesChoices.toggled(PlacePick("Japan"), kyoto))
  }

  @Test fun `years come newest first with their months, the empty months greyed`() {
    val list = WhenChoices(listOf(MonthCount(2023, 1, 4), MonthCount(2024, 6, 3), MonthCount(2024, 7, 0), MonthCount(2024, 1, 2)))
    assertEquals(listOf(2024, 2023), list.years.map { it.year })
    assertEquals(5, list.years[0].count)
    assertEquals(setOf(1, 6), list.years[0].months)
    assertEquals(2024, WhenChoices.initiallyOpen(DateFilter.Month(2024, 6)))
  }

  @Test fun `one period at a time, the chosen one cleared by a tap`() {
    assertEquals(null, WhenChoices.toggled(DateFilter.Year(2024), DateFilter.Year(2024)))
    assertEquals(DateFilter.Month(2024, 6), WhenChoices.toggled(DateFilter.Month(2024, 6), DateFilter.Year(2024)))
  }

  @Test fun `when the range's ends cross, the other end moves along`() {
    val june = LocalDate.of(2024, 6, 1).toEpochDay()
    val july = LocalDate.of(2024, 7, 1).toEpochDay()
    assertEquals(DateFilter.Custom(july, july), WhenChoices.custom(DateFilter.Custom(null, june), from = july))
    assertEquals(DateFilter.Custom(june, june), WhenChoices.custom(DateFilter.Custom(july, null), to = june))
    assertEquals(DateFilter.Custom(june, null), WhenChoices.custom(DateFilter.Year(2020), from = june))
  }

  private fun option(id: String, name: String, count: Int?, parent: String? = null) = WidgetOption(id, WidgetText.Verbatim(name), count, parent = parent)

  @Test fun `a generic list is a tree while nothing is typed, ranked on parent and name while something is`() {
    val all = listOf(option("Canon", "Canon", 5), option("Canon\u001FEOS R5", "EOS R5", 5, "Canon"), option("Fujifilm", "Fujifilm", 3), option("Fujifilm\u001FX100V", "X100V", 3, "Fujifilm"))
    assertEquals(all, genericRows(all, "", true, { it.name }))
    assertEquals(listOf("X100V"), genericRows(all, "fuji x100", true, { it.name }).map { it.name })
    assertEquals(all, genericRows(all, "fuji", false, { it.name }))
  }

  @Test fun `a row that leaves nothing is greyed unless it is chosen`() {
    assertTrue(isEmptyChoice(0, chosen = false))
    assertFalse(isEmptyChoice(0, chosen = true))
    assertFalse(isEmptyChoice(null, chosen = false))
  }
}
