package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.LiveSearchServer
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.feature.search.LocalSearchFaces
import de.opennoodle.gallery.feature.search.SearchHooks
import de.opennoodle.gallery.feature.search.SearchModel
import de.opennoodle.gallery.feature.search.SearchPictures
import de.opennoodle.gallery.feature.search.SearchScreen
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerOrigin

/** The viewer's list of results is a query of the database by id: enough to swipe through, not all of a large answer. */
private const val MOST_SHOWN = 2_000

/**
 * Slice 21: search over [scope], with what the app knows: the session's server, pictures and faces, the device's settings and
 * whether the server can be reached. The question is saved, so it is there again after the process was ended.
 */
@Composable
fun AppSearch(core: AppCore, model: MainViewModel, host: TabHost, scope: SearchScope, leave: () -> Unit, opening: SearchState = SearchState()) {
  val session = core.session ?: return
  val settings by core.appSettings.state.collectAsStateWithLifecycle()
  val coroutines = rememberCoroutineScope()
  var saved by rememberSaveable(scope) { mutableStateOf("") }
  val search = remember(core, session, scope) {
    val initial = saved.takeIf { it.isNotEmpty() }?.let { runCatching { Json.decodeFromString<SearchState>(it) }.getOrNull() } ?: opening
    val online = core.connection.link.map { it?.isAvailable == true }.stateIn(coroutines, SharingStarted.Eagerly, core.connection.link.value?.isAvailable == true)
    SearchModel(
      scope, LiveSearchServer(core.connection.transport(session)), coroutines, initial, core.appSettings, session.account.userId.toString(), online, leave,
      warmed = core.searchWarmUp()?.warmed(scope),
    )
  }
  DisposableEffect(search) { onDispose { search.close() } }
  val state by search.state.collectAsStateWithLifecycle()
  saved = Json.encodeToString(state)
  val pictures = remember(core) { SearchPictures.of(core.images) }
  DisposableEffect(pictures) { onDispose { pictures.close() } }
  val hooks = remember(core, model, settings.photoGrid) {
    SearchHooks(
      // In the viewer among the results this phone has, in their order by day; one it has not synced yet goes as a link does.
      open = { id, shown ->
        coroutines.launch {
          val row = core.timelines.rowOf(id)
          val viewer = core.viewer
          if (row != null && viewer != null) viewer.open(TimelineScope.RemoteAssets(shown.take(MOST_SHOWN)), row, origin = ViewerOrigin.Other)
          else model.navigate { it.push(Route.Asset(id)) }
        }
      },
      dayHeadings = settings.photoGrid.dayHeadings, tilesPerRow = settings.photoGrid.tilesPerRow,
    )
  }
  val faces: suspend (de.opennoodle.gallery.core.image.ImageSubject.Face, Int) -> android.graphics.Bitmap? = remember(core) {
    { face, side ->
      try {
        core.images.loader.load(ImageRequest(face, ImagePurpose.Cell, side)).picture
      } catch (e: CancellationException) {
        throw e
      } catch (_: ImageError) {
        null
      }
    }
  }
  CompositionLocalProvider(LocalSearchFaces provides faces) { SearchScreen(host, search, pictures, hooks) }
}

/** The dock's search: Photos, as its library view shows them while browsing. */
@Composable
fun PhotosSearch(core: AppCore, model: MainViewModel, host: TabHost) {
  val settings by core.appSettings.state.collectAsStateWithLifecycle()
  // The view counts only while a space is on the timeline, as on the Photos tab.
  val hasSpace by core.timelines.hasTimelineSpace.collectAsStateWithLifecycle(false)
  val view = if (hasSpace) settings.photoGrid.libraryView else LibraryView.Both
  AppSearch(core, model, host, SearchScope.Photos(view), leave = { model.navigate { it.search(false, Policy()) } })
}

/** A page's own search (slice 21): the person, the place. Without the bar, so the photos are All. */
@Composable
fun SearchDestination(route: Route.Search, core: AppCore, model: MainViewModel, leave: () -> Unit) {
  val scope = remember(route) { runCatching { Json.decodeFromString(SearchScope.serializer(), route.scope) }.getOrNull() }
  if (scope == null) {
    androidx.compose.runtime.LaunchedEffect(route) { leave() }
    return
  }
  val density = androidx.compose.ui.platform.LocalDensity.current.density
  val bottom = androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  val host = remember(density) { TabHost(Tab.Photos, DockFold(density)) }
  androidx.compose.runtime.SideEffect {
    host.room = ShellRoom(0.dp, bottom)
    host.isShown = true
  }
  OnBack(BackLayer.Page) { leave() }
  val opening = remember(route) { route.state.takeIf { it.isNotEmpty() }?.let { runCatching { Json.decodeFromString<SearchState>(it) }.getOrNull() } ?: SearchState() }
  AppSearch(core, model, host, scope, leave, opening)
}

/** Where a page's search goes. */
fun searchRoute(scope: SearchScope, state: SearchState = SearchState()) =
  Route.Search(Json.encodeToString(SearchScope.serializer(), scope), if (state.isEmpty) "" else Json.encodeToString(state))

/** Photos of one day, as cleanup's "Show that day" opens them (`cleanup_day_photos.dart`); slice 39 offers it. */
fun searchDay(day: java.time.LocalDate) =
  searchRoute(SearchScope.Photos(), SearchState().date(de.opennoodle.gallery.core.rest.search.DateFilter.Custom(day.toEpochDay(), day.toEpochDay())))
