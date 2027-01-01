package de.opennoodle.gallery.core.rest.search

import java.time.LocalDate

/**
 * A search started from elsewhere (iOS `SearchStart`): the Library on the
 * Photos tab's first page, with a reference photo, a tag, a person or a day, in place of any search open. [from] is the page its
 * people were chosen on, which says who a bare id is when they move into the Library.
 */
data class SearchStart(val state: SearchState, val from: SearchScope? = null, private val isPeopleGroup: Boolean = false) {
  /**
   * What the Library [into] takes of it: its people translated as a move would. Null where it would search nobody of those it
   * named: a space's person whose space isn't shown in the timeline, which the caller says in a toast and opens nothing for.
   */
  fun into(into: SearchScope, spaces: SearchSpaces): FiltersMove? {
    if (isPeopleGroup && into is SearchScope.Photos) return FiltersMove(state.filters)
    val move = state.filters.moved(from, into, state.isQueryMode, spaces, keepsFixed = true)
    if (state.filters.people.isNotEmpty() && move.kept.people.isEmpty()) return null
    return move
  }

  companion object {
    fun peopleGroup(people: List<PersonPick>): SearchStart = SearchStart(SearchState(Filters(people = people)), isPeopleGroup = true)

    /** The viewer's Similar photos: photos like it, photos only, by relevance; the field shows two tokens. */
    fun similar(photo: String) = SearchStart(SearchState().similarTo(photo))

    /** Words that named nothing where they were typed (the map), as a search of the Library. */
    fun words(typed: String) = SearchStart(SearchState().submit(typed))

    /** A tag chip of a photo's details: that tag alone. */
    fun tag(id: String, value: String) = SearchStart(SearchState(Filters(tags = listOf(TagPick(id, value)))))

    /** A person page's Search: the Library with that person, as their page names them. */
    fun person(page: SearchScope) = SearchStart(SearchState(Filters(people = listOfNotNull(page.fixedPerson()))), from = page)

    /** Cleanup's "Show that day": When set to that day. */
    fun day(day: LocalDate) = SearchStart(SearchState().date(DateFilter.Custom(day.toEpochDay(), day.toEpochDay())))
  }
}
