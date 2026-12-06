package de.opennoodle.gallery.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.rest.search.LiveSearchServer
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.feature.search.PageSearch
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.search.PersonFace
import de.opennoodle.gallery.feature.people.FaceKey
import de.opennoodle.gallery.feature.search.LocalRecentPeople
import de.opennoodle.gallery.feature.search.LocalSearchCovers
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.rest.search.SearchScopeEntry
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.recentsOf
import de.opennoodle.gallery.core.rest.search.standard
import de.opennoodle.gallery.core.rest.search.withRecents
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import de.opennoodle.gallery.feature.search.LocalSearchFaces
import de.opennoodle.gallery.feature.search.PeopleChoices
import de.opennoodle.gallery.feature.search.SearchControls
import de.opennoodle.gallery.ui.design.components.FacePicture
import de.opennoodle.gallery.ui.design.shell.LocalBackDepth
import de.opennoodle.gallery.feature.search.SearchCount
import de.opennoodle.gallery.feature.search.SearchMessages
import de.opennoodle.gallery.feature.search.SearchModel
import de.opennoodle.gallery.feature.search.SearchSession
import de.opennoodle.gallery.feature.search.SearchMoving
import de.opennoodle.gallery.feature.search.LocalSearchScopeName
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.SearchStart
import de.opennoodle.gallery.feature.actions.SelectionBar
import de.opennoodle.gallery.feature.actions.offeredNow
import de.opennoodle.gallery.feature.search.LocalTypingSymbols
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.shell.SearchPage
import de.opennoodle.gallery.ui.timeline.LocalGridPlace
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json

/** The signed-in session's search, for pages that start one from elsewhere (search spec 4.5, entry points). */
val LocalSearchSession = compositionLocalOf<SearchSession?> { null }

/** The port a page opens its photos through: its own, so that a search can be shown in their place (slice 21b). */
val LocalPagePort = compositionLocalOf<TimelinePort?> { null }

/** The port of the page being drawn, else the app's. */
@Composable
fun pagePort(core: AppCore): TimelinePort = LocalPagePort.current ?: core.timelines

/** The page [page] is drawn: what it opens and the grid it draws belong to it. */
@Composable
fun AsPage(core: AppCore, page: Int, content: @Composable () -> Unit) {
  val port = remember(core, page) { core.pageTimelines.of(page) }
  val place = remember(core, page) { { grid: de.opennoodle.gallery.core.api.GridPlace -> core.pageTimelines.attach(page, grid) } }
  CompositionLocalProvider(LocalPagePort provides port, LocalGridPlace provides place, LocalPageNumber provides page, content = content)
}

/**
 * The search of the signed-in session (slice 21b): one at a time, on the page the navigation says, its answer in that page's grid.
 * What it asks is kept in the navigation, so it is there again after the process ended.
 */
@Composable
fun rememberSearchSession(core: AppCore, session: Session, model: MainViewModel): SearchSession {
  val coroutines = rememberCoroutineScope()
  val search = remember(core, session) {
    val online = core.connection.link.map { it?.isAvailable == true }.stateIn(coroutines, SharingStarted.Eagerly, core.connection.link.value?.isAvailable == true)
    val server = LiveSearchServer(core.connection.transport(session))
    val user = session.account.userId.toString()
    SearchSession(
      coroutines, core.pageTimelines,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, server, inside, state, core.appSettings, session.account.userId.toString(), online, warmed = warmed)
      },
      warmed = { core.searchWarmUp()?.warmed(it) },
      save = { state -> model.navigate { it.searched { at -> at.copy(state = state) } } },
      typing = typingOf(core, user, coroutines),
      clearSelection = { page -> core.pageSelections[page]?.selection?.clear() },
    )
  }
  // Albums and spaces as where it looks (21h): the search follows the pages, and typing's `/` rows move it.
  val moving = remember(core, session, search) {
    // The spaces the timeline shows, once their list is read: the people a moving search takes along (11.3).
    val spaces = core.collections.spaces.map { list -> SearchSpaces(list.filter { it.showsInTimeline }.map { "${it.id}" }.toSet()) }
      .stateIn(coroutines, SharingStarted.Eagerly, SearchSpaces())
    val user = session.account.userId.toString()
    SearchMoving(
      search, model::navigate,
      scopeOf = { route -> PageSearch.scopeOf(route, Tab.Photos, core.photos.state.value.view, user) },
      library = { SearchScope.Photos(core.photos.state.value.view) },
      libraryAnchor = { SearchSession.anchorOf(core.pageTimelines, PageSearch.photosRoot) },
      spaces = { spaces.value },
    ).also {
      it.wire(search.typing)
      search.spaces = { spaces.value }
    }
  }
  DisposableEffect(model, moving) {
    model.follows = moving::follow
    onDispose { model.follows = { _, after -> after } }
  }
  DisposableEffect(search) { onDispose { search.follow(null) } }
  // An album or a space opened is one of "Recently opened" (search spec 4.4).
  LaunchedEffect(search) {
    model.state.map { it?.navigation?.pages?.lastOrNull()?.route }.distinctUntilChanged().collect { route ->
      val scope = when (route) {
        is Route.Album -> SearchScope.Album("${route.id}")
        is Route.Space -> SearchScope.Space("${route.id}")
        is Route.SpaceAlbum -> SearchScope.SpaceAlbum("${route.album}")
        else -> null
      }
      scope?.let(search.typing::opened)
    }
  }
  return search
}

/**
 * Typing for [user]'s searches (slice 21g): its recents kept in their settings, and the albums and spaces it moves to, followed only
 * while its panel shows. Actions, moves and the add-to pickers are wired by slices 21h and 21i; until then their rows are greyed.
 */
private fun typingOf(core: AppCore, user: String, work: kotlinx.coroutines.CoroutineScope) = TypingModel(work).apply {
  keep = { recents -> core.appSettings.change { it.copy(search = it.search.withRecents(user, recents)) } }
  restore(core.appSettings.state.value.search.recentsOf(user))
  actions = TypingAction.standard
  lists = combine(core.collections.albums, core.collections.spaces) { albums, spaces ->
    albums.map { album ->
      SearchScopeEntry(
        SearchScope.Album("${album.id}", album.name), album.name, album.photos, album.cover?.ref?.remote?.toString(),
        canAdd = album.role == AlbumRole.Owner || album.role == AlbumRole.Editor,
      )
    } + spaces.map { space ->
      SearchScopeEntry(
        SearchScope.Space("${space.id}", space.name), space.name, space.photos, space.cover?.ref?.remote?.toString(), spaceColor(space.color),
        canAdd = space.role == SpaceRole.Owner || space.role == SpaceRole.Editor,
      )
    }
  }
}

/** A space's colour, "#rrggbb", as typing's covers take it; none is 0. */
private fun spaceColor(color: String?): Long = color?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16) ?: 0L

/** Opens a search on the page shown, as the dock's Search does; [scope] stands for the page's own, to name a person. */
fun startSearch(core: AppCore, navigation: Navigation, policy: Policy, state: SearchState = SearchState(), scope: SearchScope? = null): Navigation {
  val user = core.session?.account?.userId?.toString()
  val view = core.photos.state.value.view
  val started = PageSearch.start(navigation, policy, view, user, state) { SearchSession.anchorOf(core.pageTimelines, it) }
  return if (scope == null) started else started.searched { it.copy(scope = PageSearch.encode(scope)) }
}

/** Slices 21b and 21d: the dock's Search, its quick bar, field and ✕, the pickers, and the count in the searched page's title. */
fun searchPage(core: () -> AppCore, search: SearchSession): SearchPage = SearchPage(
  start = { navigation, policy -> startSearch(core(), navigation, policy) },
  chrome = { close -> SearchChrome(core(), search, close) },
  count = { grouping ->
    val at by search.at.collectAsStateWithLifecycle()
    val own = ownCount(core(), search, at?.page)
    search.model.collectAsStateWithLifecycle().value?.let { SearchCount(it, grouping, selected = selectedOn(core(), at?.page), ownCount = own) }
  },
  holdsSelection = { page -> core().pageSelections[page] != null },
  list = { close -> ListSearchChrome(core(), close) },
)

/** How many photos [page] has of its own while the search on it asks nothing and shows them (A11); null otherwise. */
@Composable
private fun ownCount(core: AppCore, search: SearchSession, page: Int?): Int? {
  val shows by search.showsPage.collectAsStateWithLifecycle()
  val own = remember(core, page, shows) { if (shows && page != null) core.pageTimelines.ownOn(page) else null } ?: return null
  val state by own.state.collectAsStateWithLifecycle()
  return (state as? de.opennoodle.gallery.core.api.TimelineState.Ready)?.snapshot?.size
}

/** How many photos are selected on [page], as its bar has them. */
@Composable
private fun selectedOn(core: AppCore, page: Int?): Int {
  val actions = core.pageSelections[page]
  val state = remember(actions) { actions?.selection?.state ?: kotlinx.coroutines.flow.MutableStateFlow(de.opennoodle.gallery.core.api.SelectionState.Empty) }
  return state.collectAsStateWithLifecycle().value.size
}

@Composable
private fun SearchChrome(core: AppCore, search: SearchSession, close: () -> Unit) {
  val model by search.model.collectAsStateWithLifecycle()
  val at by search.at.collectAsStateWithLifecycle()
  val open = model ?: return
  // The pictures of faces are People's; a space's person by its space, never through the owner's endpoint.
  val faces = remember(core) {
    { face: PersonFace, side: Int ->
      RemoteId.parse(face.id)?.let { id ->
        val space = if (face.type == "space-person") face.spaceId?.let(RemoteId::parse) else null
        val key = FaceKey(PersonRef(id, space), null, side)
        FacePicture(key, { core.faces.peek(key) }, { core.faces.load(key) })
      }
    }
  }
  // Who was updated last, read only while the People picker shows it (search spec 4.2).
  val recent: @Composable () -> List<String> = {
    val people by remember(core) { core.collections.people.list(PeopleQuery()) }.collectAsStateWithLifecycle(null)
    remember(people) { PeopleChoices.recentIds(people?.people.orEmpty().map { "${it.ref.id}" to it.updatedAt }) }
  }
  // Albums' and spaces' covers in typing's rows (search spec 4.4).
  val covers = remember(core) {
    { cover: String, side: Int ->
      RemoteId.parse(cover)?.let { id -> FacePicture("cover:$cover:$side", { null }, { core.collectionPictures.photo(id, side) }) }
    }
  }
  CompositionLocalProvider(
    LocalSearchFaces provides faces, LocalRecentPeople provides recent, LocalBackDepth provides (at?.depth ?: 0), LocalSearchCovers provides covers,
    LocalSearchScopeName provides { scope -> scopeName(core, scope) },
  ) {
    Box(Modifier.fillMaxSize()) {
      // Under the page's title, which keeps the count; above the field.
      val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 72.dp
      // Asking nothing, the page shows its own photos, with its own empty state (A11).
      val showsPage by search.showsPage.collectAsStateWithLifecycle()
      if (!showsPage) SearchMessages(open, Modifier.padding(top = top, bottom = 88.dp))
      // The searched page's selection (4.5): its bar stands where the quick bar was, the field reads "Search or act on 12".
      val page = at?.page
      DisposableEffect(core, page) {
        core.pageSelections.searched = page
        onDispose { if (core.pageSelections.searched == page) core.pageSelections.searched = null }
      }
      val actions = core.pageSelections[page]
      val selected = selectedOn(core, page)
      val asking by search.asking.collectAsStateWithLifecycle()
      CompositionLocalProvider(
        LocalTypingSymbols provides { name -> actions?.offeredNow()?.firstOrNull { actionSymbol(it.action) == name }?.icon },
      ) {
        SearchControls(
          open, close, selected = selected, typing = search.typing, dropped = search.dropped, said = search.said, asking = asking,
          selectionBar = actions?.let { bar -> { SelectionBar(bar, inline = true) } },
        )
      }
    }
  }
}

/** The name of the album or space a scope pill stands for (4.7), as the collections have it; null while it is not here. */
@Composable
private fun scopeName(core: AppCore, scope: SearchScope): String? {
  val flow = remember(core, scope) {
    when (scope) {
      is SearchScope.Album -> RemoteId.parse(scope.album)?.let { id -> core.collections.album(id).map { it?.album?.name } }
      is SearchScope.SpaceAlbum -> RemoteId.parse(scope.album)?.let { id -> core.collections.album(id).map { it?.album?.name } }
      is SearchScope.Space -> RemoteId.parse(scope.space)?.let { id -> core.collections.space(id).map { it?.name } }
      else -> null
    }
  }
  return (flow ?: return scope.name).collectAsStateWithLifecycle(scope.name).value
}

/**
 * A search route of an older version, or Cleanup's "Show that day" ([searchDay]; search spec 4.5, D14): the Library searched for it,
 * on the Photos tab, as every entry point opens it. The route itself goes.
 */
@Composable
fun SearchDestination(route: Route.Search, core: AppCore, model: MainViewModel, id: Int) {
  LaunchedEffect(route, id) {
    val state = route.state.takeIf { it.isNotEmpty() }?.let { runCatching { Json.decodeFromString<SearchState>(it) }.getOrNull() } ?: SearchState()
    val policy = Policy(readOnly = core.appSettings.state.value.readOnly)
    model.navigate { now -> searchLibrary(core, now.leave(id), policy, SearchStart(state), SearchSpaces()) ?: now.leave(id) }
  }
}

/** Where a page's search goes. */
fun searchRoute(scope: SearchScope, state: SearchState = SearchState()) =
  Route.Search(Json.encodeToString(SearchScope.serializer(), scope), if (state.isEmpty) "" else Json.encodeToString(state))

/** Photos of one day, as cleanup's "Show that day" opens them (`cleanup_day_photos.dart`), as a route of an older version would. */
fun searchDay(day: java.time.LocalDate) = searchRoute(SearchScope.Photos(), dayState(day))

/** When set to [day] alone, and nothing else. */
fun dayState(day: java.time.LocalDate) = SearchState().date(de.opennoodle.gallery.core.rest.search.DateFilter.Custom(day.toEpochDay(), day.toEpochDay()))

/**
 * Cleanup's "Show that day" (search spec 4.5 "Entry points", D14): a Library search on the Photos tab with When set to the day, in
 * place of any search open, as [library] opens it ([searchLibrary]); nothing where it opens none.
 */
fun showDayOf(navigate: ((Navigation) -> Navigation) -> Unit, library: (Navigation, SearchStart) -> Navigation?): (java.time.LocalDate) -> Unit = { day ->
  navigate { now -> library(now, SearchStart(dayState(day))) ?: now }
}
