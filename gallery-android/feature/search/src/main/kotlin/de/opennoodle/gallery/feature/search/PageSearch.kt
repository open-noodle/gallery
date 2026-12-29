package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.SearchStopAt
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchJson
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.TypingModel

/**
 * What the dock's Search does on a page (iOS `PageSearch`): a search of the page's photos where it has a scope,
 * else a search of the Library on the Photos tab. The lists (Albums, Spaces, People, Places, the map, Memories and the others
 * [listOf] names) search themselves where they are.
 */
object PageSearch {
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

  /** The list [route], a page of the stack, or a tab's first page when null, searches itself; null: it is no list. */
  fun listOf(route: Route?, tab: Tab): SearchedList? = when (val shown = route ?: tab.route) {
    null -> when (tab) {
      Tab.Albums -> SearchedList.Albums
      Tab.Spaces -> SearchedList.Spaces
      else -> null
    }
    Route.People -> SearchedList.People()
    is Route.SpacePeople -> SearchedList.People("${shown.space}")
    Route.Places -> SearchedList.Places
    is Route.Map -> SearchedList.Map
    is Route.SpaceAlbums -> SearchedList.SpaceAlbums("${shown.space}", shown.folder?.toString())
    Route.Memories -> SearchedList.Memories
    Route.SharedLinks -> SearchedList.SharedLinks
    Route.Partners -> SearchedList.Partners
    is Route.Folder -> SearchedList.Folder(shown.path)
    Route.DeviceAlbums -> SearchedList.DeviceAlbums
    // Every page is named, so that a new one has to say what Search does on it. These have a scope of their own ([scopeOf]).
    is Route.Album, is Route.Space, is Route.SpaceAlbum, is Route.Person, is Route.Place, is Route.Photos -> null
    // Photos the server's search has no scope for: a partner's, a device album's and the locked ones.
    is Route.Partner, is Route.DeviceAlbum, Route.LockedFolder -> null
    // One photo or one memory, forms and the settings have nothing to narrow, nor has the Library's first page.
    Route.Connect, Route.Settings, Route.LanguageSettings, Route.PreferenceSettings, Route.PhotoGridSettings, Route.ViewerSettings, Route.AdvancedSettings,
    is Route.HeaderSettings, Route.NetworkingSettings, Route.SyncStatus, Route.WhatsNew, Route.BarSettings, Route.Collections, is Route.Troubleshoot, Route.Logs,
    Route.Licenses, Route.DeviceIndex, Route.Backup, Route.BackupAlbums, Route.BackupOptions, Route.BackupVerify, Route.FreeUpSpace, is Route.BackupPhotos,
    is Route.BackupChecked, Route.NotificationSettings, is Route.Asset, is Route.AlbumActivity, is Route.SpaceMembers, is Route.SpacePreferences, is Route.AddPhotos, is Route.Memory,
    is Route.SharedLink, is Route.NewLink, is Route.Search, Route.Cleanup, is Route.CleanupRewind, is Route.CleanupQueue, is Route.CleanupYear, is Route.Incoming,
    is Route.OpenedFile,
    -> null
  }

  /** The list [navigation] searches, as App holds what is typed in it; null while none is. */
  fun listOf(navigation: Navigation): SearchedList? = navigation.listSearch?.let { at ->
    listOf(if (at.depth == 0) null else navigation.pages[at.depth - 1].route, at.tab)
  }

  /**
   * [navigation] with a search open: on its top page where that has a scope, a list searched where it is, else on the Photos tab's first page, the pages above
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
    if (!policy.canSearch || navigation.listShown) return navigation
    val top = navigation.pages.lastOrNull()?.route
    if (listOf(top, navigation.tab) != null) return navigation.searchList(policy)
    val here = scopeOf(top, navigation.tab, view, user)
    val on = if (here != null) navigation else navigation.copy(tab = Tab.Photos, pages = emptyList()).endList()
    val scope = here ?: SearchScope.Photos(view)
    val page = on.topPage
    return on.search(SearchAt(on.tab, on.pages.size, page, encode(scope), encode(state), place(page)), policy)
  }

  /**
   * [start], with the keyboard: a search of photos it opens takes the focus at once, as the lists' own searches do. A search opened
   * with something to show (similar photos, a tag) goes another way and leaves the keyboard down.
   */
  fun typing(typing: TypingModel, start: (Navigation, Policy) -> Navigation): (Navigation, Policy) -> Navigation = { now, policy ->
    // Not where a list's search opened: nothing would take what is asked for, and the next search of photos would.
    start(now, policy).also { if (it.searching && !now.searching) typing.want() }
  }

  /**
   * A search from elsewhere (iOS `searchLibrary`): the Library on the Photos tab's first page, depth 0, in
   * place of any search open, the pages above it closed. Null where it opens nothing: read-only mode, or a person the Library can't
   * take, which the caller says in a toast.
   */
  fun library(
    navigation: Navigation,
    policy: Policy,
    view: LibraryView,
    user: String?,
    start: de.opennoodle.gallery.core.rest.search.SearchStart,
    spaces: de.opennoodle.gallery.core.rest.search.SearchSpaces,
    place: (Int) -> SearchAnchor? = { null },
  ): Navigation? {
    if (!policy.canSearch) return null
    val move = start.into(SearchScope.Photos(view), spaces) ?: return null
    val base = navigation.copy(tab = Tab.Photos, pages = emptyList(), search = null).endList()
    val started = start(base, policy, view, user, start.state.copy(filters = move.kept), place)
    // Android keeps one stack, the shown tab's: the one left is kept as the search's way back, which ending the search returns to
    // (Navigation.endSearch), and typing's "Back to …" too. The Photos tab's first page leaves nothing behind.
    val left = navigation.copy(search = null).endList()
    if (left.tab == Tab.Photos && left.pages.isEmpty()) return started
    val scope = start.from
      ?: left.pages.asReversed().firstNotNullOfOrNull { scopeOf(it.route, left.tab, view, user) }
      ?: scopeOf(null, left.tab, view, user)
      ?: SearchScope.Photos(view)
    val stop = SearchStopAt(left.tab, left.pages.size, left.topPage, encode(scope), place(left.topPage), pages = left.pages)
    return started.searched { it.copy(trail = listOf(stop)) }
  }

  fun encode(scope: SearchScope): String = SearchJson.encode(scope)

  fun encode(state: SearchState): String = SearchJson.encode(state)

  /** Null: a scope this version cannot read, which drops the search. */
  fun scopeOf(at: SearchAt): SearchScope? = SearchJson.scope(at.scope)

  /** Leniently: what cannot be read is no filter. */
  fun stateOf(at: SearchAt): SearchState = SearchJson.state(at.state)

  /** The tab's first page of the Photos tab, where the Library is searched. */
  val photosRoot: Int get() = Page.rootOf(Tab.Photos)
}
