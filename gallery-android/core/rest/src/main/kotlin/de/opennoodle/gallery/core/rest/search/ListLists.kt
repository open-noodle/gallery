package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.CountryNames
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

// The four lists' search (iOS `searchAlbums`, `searchSpaces`, `peopleMatching`, `placesMatching`): each
// list is matched with `ListMatch` in the order it is sorted in, and the one list searched at a time is held by [ListSearch].

/**
 * The Albums list's search: by name or description, of the owners chosen with `@` (any of them), in the list's own order. An album
 * whose owner has not been synced is nobody's, so it is left out once an owner is chosen.
 */
fun searchAlbums(albums: List<Album>, query: ListQuery): List<Album> {
  val owners = query.tokens.map { it.id }.toSet()
  val theirs = if (owners.isEmpty()) albums else albums.filter { album -> album.owner?.let { "${it.id}" in owners } == true }
  return ListMatch.kept(theirs, query.words) { listOf(it.name, it.description) }
}

/** The owners `@` offers on the Albums list, each once, with how many albums are theirs. */
fun albumOwners(albums: List<Album>): List<ListPerson> =
  ListMatch.people(albums) { album -> album.owner?.let { listOf(ListToken("${it.id}", it.name)) }.orEmpty() }

/** The Spaces list's filter row while it is searched: All · My spaces · Shared with me. */
enum class SpaceFilter { All, Mine, SharedWithMe }

/**
 * The Spaces list's search: by name, with **every** member chosen with `@`, and whose [filter] says, in the list's own order. A
 * role that has not arrived is not the viewer's own.
 */
fun searchSpaces(spaces: List<Space>, query: ListQuery, filter: SpaceFilter = SpaceFilter.All): List<Space> {
  val with = query.tokens.map { it.id }.toSet()
  val kept = spaces.filter { space ->
    val wanted = when (filter) {
      SpaceFilter.All -> true
      SpaceFilter.Mine -> space.role == SpaceRole.Owner
      SpaceFilter.SharedWithMe -> space.role != SpaceRole.Owner
    }
    wanted && space.members.map { "${it.user.id}" }.containsAll(with)
  }
  return ListMatch.kept(kept, query.words) { listOf(it.name) }
}

/** The members `@` offers on the Spaces list, the viewer not among them, each once with how many spaces they are in. */
fun spaceMembers(spaces: List<Space>, viewer: RemoteId?): List<ListPerson> = ListMatch.people(spaces) { space ->
  space.members.filter { it.user.id != viewer }.map { ListToken("${it.user.id}", it.user.name) }
}

/** People by name, in the page's order; somebody without a name only while nothing is typed. */
fun peopleMatching(people: List<Person>, typed: String): List<Person> =
  ListMatch.kept(people, typed) { if (it.hasName) listOf(it.name) else emptyList() }

/** Cities by their own name or their country's, in English or as a reader of [locale] says it, in the list's order. */
fun placesMatching(places: List<Place>, typed: String, locale: Locale = Locale.ENGLISH): List<Place> = ListMatch.kept(places, typed) { place ->
  listOfNotNull(place.city, place.country, place.country?.let { CountryNames.shown(it, locale) })
}

/**
 * The map's search (iOS `mapPlacesMatching`): which cities and countries of [markers] what is [typed] names, matched as the Places
 * page matches them. Null with nothing typed: every photo shows, those the server named no place for too. The pins and the photos
 * listed below them are both narrowed by these names, so they are always the same photos.
 */
fun mapPlacesMatching(markers: MapMarkers, typed: String, locale: Locale = Locale.ENGLISH): Set<String>? {
  if (Fuzzy.isBlank(typed)) return null
  val cities = LinkedHashSet<String>()
  val countries = LinkedHashSet<String>()
  for (i in 0 until markers.size) {
    markers.city(i)?.let(cities::add)
    markers.country(i)?.let(countries::add)
  }
  return ListMatch.kept(cities.toList(), typed) { listOf(it) }.toSet() +
    ListMatch.kept(countries.toList(), typed) { listOf(it, CountryNames.shown(it, locale)) }
}

/** The photos taken in one of [places], by the city or the country; null is all of them. */
fun markersIn(markers: MapMarkers, places: Set<String>?): MapMarkers =
  if (places == null) markers else markers.only { markers.city(it) in places || markers.country(it) in places }

/** The list a list search searches: a tab's, or a page's. A space's People is that space's, a folder's that folder's. */
sealed interface SearchedList {
  data object Albums : SearchedList
  data object Spaces : SearchedList
  data class People(val space: String? = null) : SearchedList
  data object Places : SearchedList

  /** The photos of the map, by the city or country they were taken in. */
  data object Map : SearchedList
  data class SpaceAlbums(val space: String, val folder: String? = null) : SearchedList
  data object Memories : SearchedList
  data object SharedLinks : SearchedList
  data object Partners : SearchedList
  data class Folder(val path: String) : SearchedList
  data object DeviceAlbums : SearchedList
}

/** The list searched now, and what its field holds. */
data class ListSearchOpen(val list: SearchedList, val query: ListQuery = ListQuery())

/**
 * The one list search of the app: App says which list the navigation searches; the list reads what is
 * typed and filters itself by it, and the field writes it. Another list, or none, starts from nothing: what was typed is the list
 * search's, never kept.
 */
class ListSearch {
  private val shown = MutableStateFlow<ListSearchOpen?>(null)
  private var asked = false

  val open: StateFlow<ListSearchOpen?> = shown.asStateFlow()

  /** [list] is searched now; null: none is. */
  fun follow(list: SearchedList?) {
    if (shown.value?.list == list) return
    shown.value = list?.let(::ListSearchOpen)
    asked = false
  }

  /** What the field holds; nothing while no list is searched. */
  fun set(query: ListQuery) {
    shown.value = shown.value?.copy(query = query)
  }

  /** Everything again: nothing typed, no person. The search stays open. */
  fun clear() = set(ListQuery())

  /** [list] is the one searched, with what is typed; null while it is not. */
  fun of(list: SearchedList): ListSearchOpen? = shown.value?.takeIf { it.list == list }

  /**
   * The keyboard opens at once, once per list search: true the first time it is asked. An item opened from the list and closed
   * again brings the list back without it.
   */
  fun firstShow(): Boolean {
    if (shown.value == null || asked) return false
    asked = true
    return true
  }
}
