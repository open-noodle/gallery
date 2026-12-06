package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.rest.search.CountryOption
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.SuggestionMatcher
import de.opennoodle.gallery.core.rest.search.WidgetOption

// What the pickers list (Android search spec 4.2, iOS `SearchSheets.swift`), from the options already loaded: nothing here asks the
// server. Pure, so it runs on the JVM.

/**
 * How a picker's list matches what is typed in its search field (spec 6.1). Slice 21g's fuzzy matcher takes this place; until then
 * [PlainMatcher] stands in.
 */
interface PickerMatcher {
  /** The words of [text], folded; none: nothing is typed. */
  fun words(text: String): List<String>

  /** Whether [name] matches [typed]: every typed word some word of the name. Blank text matches everything. */
  fun matches(name: String, typed: String): Boolean

  /** Those of [items] that match, the best first; blank text keeps them as they are. */
  fun <T> ranked(items: List<T>, typed: String, name: (T) -> String, count: (T) -> Int?): List<T>
}

/**
 * A matcher without typos, for until 21g's fuzzy one: every typed word begins a word of the name, in any order. The best has the most
 * words matched whole, then the name's own words exactly, then the larger count, then the list's own order.
 */
object PlainMatcher : PickerMatcher {
  private val split = Regex("[^\\p{L}\\p{N}]+")

  override fun words(text: String): List<String> = SuggestionMatcher.fold(text).split(split).filter { it.isNotEmpty() }

  private fun score(name: String, typed: List<String>): Int? {
    if (typed.isEmpty()) return 0
    val words = words(name)
    var whole = 0
    for (word in typed) {
      if (words.none { it.startsWith(word) }) return null
      if (word in words) whole++
    }
    return whole * 2 + if (typed.sorted() == words.sorted()) 1 else 0
  }

  override fun matches(name: String, typed: String) = score(name, words(typed)) != null

  override fun <T> ranked(items: List<T>, typed: String, name: (T) -> String, count: (T) -> Int?): List<T> {
    val words = words(typed)
    if (words.isEmpty()) return items
    return items.mapIndexedNotNull { i, item -> score(name(item), words)?.let { Triple(item, it, i) } }
      .sortedWith(compareByDescending<Triple<T, Int, Int>> { it.second }.thenByDescending { count(it.first) ?: 0 }.thenBy { it.third })
      .map { it.first }
  }
}

/** Folded, those without a name last, else as listed. */
internal fun <T> byFoldedName(items: List<T>, name: (T) -> String): List<T> =
  items.filter { name(it).isNotBlank() }.sortedBy { SuggestionMatcher.fold(name(it).trim()) } + items.filter { name(it).isBlank() }

/**
 * The People picker (4.2, B17): the page's own person first and not tappable, then those chosen, then the others in the chosen order,
 * or the best matches while a name is typed. The Recent row is the 7 most recently updated people the filters leave, hidden while
 * typing. All, People and Pets only from a server that tells them apart, while a pet is there or the choice is not All.
 */
class PeopleChoices(
  people: List<PersonOption>?,
  filters: Filters,
  val fixed: PersonPick?,
  recentIds: List<String>,
  byName: Boolean,
  type: PeopleFilter,
  typed: String,
  matcher: PickerMatcher = PlainMatcher,
) {
  val selected: List<PersonPick> = filters.people.filter { it.filterId != fixed?.filterId }
  val showsType: Boolean
  val recent: List<PersonOption>
  val matches: List<PersonOption>

  /** Still on its way. */
  val isLoading: Boolean = people == null

  init {
    val all = people.orEmpty()
    val taken = (filters.people.map { it.filterId } + listOfNotNull(fixed?.filterId)).toSet()
    val tellsPets = all.any { it.isPet != null }
    showsType = tellsPets && (type != PeopleFilter.All || all.any { it.isPet == true })
    val others = all.filter { option ->
      option.filterId !in taken && when (if (tellsPets) type else PeopleFilter.All) {
        PeopleFilter.All -> true
        PeopleFilter.People -> option.isPet != true
        PeopleFilter.Pets -> option.isPet == true
      }
    }
    val isTyped = matcher.words(typed).isNotEmpty()
    matches = when {
      isTyped -> matcher.ranked(others, typed, { it.name }, { it.count })
      // The server sends the most photographed first.
      byName -> byFoldedName(others) { it.name }
      else -> others
    }
    recent = if (isTyped) emptyList() else {
      val byId = others.associateBy { it.profileId ?: idOf(it.filterId) }
      recentIds.mapNotNull(byId::get).take(RECENT)
    }
  }

  /** Every cell in its order: the page's person, the chosen, then the others. */
  val chosen: List<PersonPick> get() = listOfNotNull(fixed) + selected

  companion object {
    const val RECENT = 7

    /** What follows the kind of a filter id: `person:<id>` is `<id>`. */
    fun idOf(filterId: String) = filterId.substringAfter(':')

    /** The ids of [people], the most recently updated first; those never updated are left out. */
    fun recentIds(people: List<Pair<String, Long?>>): List<String> =
      people.withIndex().mapNotNull { (i, p) -> p.second?.let { Triple(p.first, it, i) } }
        .sortedWith(compareByDescending<Triple<String, Long, Int>> { it.second }.thenBy { it.third }).map { it.first }
  }
}

/**
 * The Places picker (4.2): countries with counts, each opening its cities. What is typed opens a country at the cities it matches
 * ("kyo" opens Japan at Kyoto), or keeps a country that matches itself. Tapping the chosen place again clears it.
 */
class PlacesChoices(countries: List<CountryOption>?, place: PlacePick?, open: Set<String>, byName: Boolean, typed: String, matcher: PickerMatcher = PlainMatcher) {
  class Row(val country: CountryOption, val cities: List<CityOption>, val isOpen: Boolean, val isSelected: Boolean, val canOpen: Boolean)

  val isLoading = countries == null
  val rows: List<Row>

  init {
    val isTyped = matcher.words(typed).isNotEmpty()
    val ordered = countries.orEmpty().let { if (byName) byFoldedName(it) { c -> c.country } else it }
    rows = ordered.mapNotNull { country ->
      val cities = country.cities.orEmpty().let { if (byName) byFoldedName(it) { c -> c.city } else it }
      val hits = if (isTyped) cities.filter { matcher.matches(it.city, typed) } else emptyList()
      if (!matcher.matches(country.country, typed) && hits.isEmpty()) return@mapNotNull null
      Row(
        country, hits.ifEmpty { cities }, hits.isNotEmpty() || country.country in open,
        isSelected = place?.country == country.country && place.city == null, canOpen = cities.isNotEmpty(),
      )
    }
  }

  companion object {
    /** What the picker opens with: the country of the chosen city. */
    fun initiallyOpen(place: PlacePick?): Set<String> = if (place?.city == null) emptySet() else setOfNotNull(place.country)

    fun toggled(tapped: PlacePick, current: PlacePick?): PlacePick? =
      if (current?.country == tapped.country && current?.city == tapped.city) null else tapped
  }
}

/** The When picker (4.2): the years, newest first, with their counts and the months that have photos. One period at a time. */
class WhenChoices(months: List<MonthCount>?) {
  class Year(val year: Int, val count: Int, val counts: Map<Int, Int>) {
    /** The months with photos, January 1; the others are greyed. */
    val months: Set<Int> get() = counts.filterValues { it > 0 }.keys
  }

  val isLoading = months == null
  val years: List<Year> = months.orEmpty().groupBy { it.year }.map { (year, of) ->
    Year(year, of.sumOf { it.count }, of.groupBy { it.month }.mapValues { (_, m) -> m.sumOf { it.count } })
  }.sortedByDescending { it.year }

  companion object {
    /** The year that opens with the picker: the chosen one's. */
    fun initiallyOpen(date: DateFilter?): Int? = when (date) {
      is DateFilter.Year -> date.year
      is DateFilter.Month -> date.year
      else -> null
    }

    fun toggled(tapped: DateFilter, current: DateFilter?): DateFilter? = if (current == tapped) null else tapped

    /** A range of one's own with [from] or [to] set; the other end moves along where they would cross. Days since 1970. */
    fun custom(current: DateFilter?, from: Long? = null, to: Long? = null): DateFilter.Custom {
      val now = current as? DateFilter.Custom ?: DateFilter.Custom()
      var start = from ?: now.from
      var end = to ?: now.to
      if (start != null && end != null && start > end) if (from != null) end = start else start = end
      return DateFilter.Custom(start, end)
    }
  }
}

/**
 * A generic picker's rows (4.2): a tree while nothing is typed (cities under countries, models under makes, indented); ranked on
 * "parent + name" while something is.
 */
internal fun genericRows(all: List<WidgetOption>, typed: String, searchable: Boolean, label: (WidgetOption) -> String, matcher: PickerMatcher = PlainMatcher): List<WidgetOption> {
  if (!searchable || matcher.words(typed).isEmpty()) return all
  val names = all.associate { it.id to label(it) }
  return matcher.ranked(all, typed, { o -> listOfNotNull(o.parent?.let(names::get), names[o.id]).joinToString(" ") }, { it.count })
}

/** A row that would leave nothing and is not chosen is greyed and cannot be tapped (#910). */
internal fun isEmptyChoice(count: Int?, chosen: Boolean) = count == 0 && !chosen
