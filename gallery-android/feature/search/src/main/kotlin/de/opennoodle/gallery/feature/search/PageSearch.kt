package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * What the dock's Search does on a page (search spec 4.7, iOS `PageSearch`): a search of the page's photos where it has a scope,
 * else a search of the Library on the Photos tab. The lists (Albums, Spaces, People, Places) search the Library until 21j.
 */
object PageSearch {
  private val json = Json { ignoreUnknownKeys = true }

  /**
   * The scope of [route], a page of the stack, or of a tab's first page when null; null where the page has none. [user] is whose
   * archive and recent lists are.
   */
  fun scopeOf(route: Route?, tab: Tab, view: LibraryView, user: String?): SearchScope? = when (val shown = route ?: tab.route) {
    null -> if (tab == Tab.Photos) SearchScope.Photos(view) else null
    is Route.Album -> SearchScope.Album("${shown.id}")
    is Route.Space -> SearchScope.Space("${shown.id}")
    is Route.SpaceAlbum -> SearchScope.SpaceAlbum("${shown.album}")
    is Route.Person -> shown.space?.let { SearchScope.SpacePerson("$it", "${shown.id}") } ?: SearchScope.PersonalPerson("${shown.id}")
    is Route.Place -> SearchScope.Place(shown.city)
    is Route.Photos -> when (shown.list) {
      PhotoList.Favorites -> SearchScope.Favorites
      PhotoList.Videos -> SearchScope.Videos
      PhotoList.Archive -> user?.let(SearchScope::Archive)
      PhotoList.RecentlyAdded -> user?.let(SearchScope::RecentlyAdded)
      PhotoList.RecentlyTaken -> user?.let(SearchScope::RecentlyTaken)
      // An explicit no-scope, as on iOS.
      PhotoList.Trash -> null
    }
    else -> null
  }

  /**
   * [navigation] with a search open: on its top page where that has a scope, else on the Photos tab's first page, the pages above
   * it closed. [place] is where a page's grid stands now. Read-only mode opens nothing.
   */
  fun start(
    navigation: Navigation,
    policy: Policy,
    view: LibraryView,
    user: String?,
    state: SearchState = SearchState(),
    place: (Int) -> SearchAnchor? = { null },
  ): Navigation {
    if (!policy.canSearch) return navigation
    val here = scopeOf(navigation.pages.lastOrNull()?.route, navigation.tab, view, user)
    val on = if (here != null) navigation else navigation.copy(tab = Tab.Photos, pages = emptyList())
    val scope = here ?: SearchScope.Photos(view)
    val page = on.topPage
    return on.search(SearchAt(on.tab, on.pages.size, page, encode(scope), encode(state), place(page)), policy)
  }

  fun encode(scope: SearchScope): String = json.encodeToString(SearchScope.serializer(), scope)

  fun encode(state: SearchState): String = if (state.isEmpty) "" else json.encodeToString(SearchState.serializer(), state)

  /** Null: a scope this version cannot read, which drops the search (5.4). */
  fun scopeOf(at: SearchAt): SearchScope? = try {
    json.decodeFromString(SearchScope.serializer(), at.scope)
  } catch (_: SerializationException) {
    null
  } catch (_: IllegalArgumentException) {
    null
  }

  /** Leniently: what cannot be read is no filter. */
  fun stateOf(at: SearchAt): SearchState = if (at.state.isEmpty()) SearchState() else try {
    json.decodeFromString(SearchState.serializer(), at.state)
  } catch (_: SerializationException) {
    SearchState()
  } catch (_: IllegalArgumentException) {
    SearchState()
  }

  /** The tab's first page of the Photos tab, where the Library is searched. */
  val photosRoot: Int get() = Page.rootOf(Tab.Photos)
}
