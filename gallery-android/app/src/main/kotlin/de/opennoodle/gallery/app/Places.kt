package de.opennoodle.gallery.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.SearchStart
import de.opennoodle.gallery.feature.places.EditLocation
import de.opennoodle.gallery.feature.places.LocationEdits
import de.opennoodle.gallery.feature.places.MapKit
import de.opennoodle.gallery.feature.places.MapModel
import de.opennoodle.gallery.feature.places.MapPage
import de.opennoodle.gallery.feature.places.MapServer
import de.opennoodle.gallery.feature.places.OpenPhoto
import de.opennoodle.gallery.feature.places.PhotosHost
import de.opennoodle.gallery.feature.places.PhotosState
import de.opennoodle.gallery.feature.places.PlaceModel
import de.opennoodle.gallery.feature.places.PlaceScreen
import de.opennoodle.gallery.feature.places.PlacesModel
import de.opennoodle.gallery.feature.places.PlacesPage
import de.opennoodle.gallery.ui.design.components.listSearchRoom
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot

/** What the server says of maps. Of one whose features are not read yet nothing is said to be off. */
internal fun mapServer(facts: ServerFacts, link: ServerLink?): MapServer {
  val can = facts.capabilities()
  return MapServer(facts.config?.mapLightStyleUrl, facts.config?.mapDarkStyleUrl, can.loaded && Capability.Map !in can, link?.isAvailable == true)
}

/** For the Library's `PlacesShelf`. */
@Composable
fun rememberPlaces(core: AppCore): PlacesModel {
  val scope = rememberCoroutineScope()
  return remember(core) { PlacesModel(scope, core.collections, core.mapServer) }
}

/**
 * Where [assets] were taken, for the viewer (15, 23) and a selection (16) to show: a dialog. [onEdited] is told how many have it now.
 */
@Composable
fun EditLocationOf(assets: List<RemoteId>, core: AppCore, onEdited: (MutationResult) -> Unit, onClose: () -> Unit) {
  val server by core.mapServer.collectAsStateWithLifecycle(MapServer(isOnline = false))
  EditLocation(assets, remember(core) { LocationEdits(core.collections, core.mutations) }, core.mapKit, server, onEdited, onClose)
}

/** A photo of a place or of the map opens in the viewer among those it is seen with, so that a swipe goes on to the next (#1473). */
internal fun openAmong(view: (TimelineScope, RowKey) -> Unit) = OpenPhoto { photo, among -> view(among, photo.row) }

/** Places and the map. */
@Composable
fun PlacesDestination(page: Int, route: Route, core: AppCore, model: MainViewModel, leave: () -> Unit) {
  val scope = rememberCoroutineScope()
  val pictures = core.placePictures
  val open: (Route) -> Unit = remember(model) { { to -> model.navigate { it.push(to) } } }
  val onOpen = remember(core) { openAmong { scope, row -> core.viewer?.open(scope, row) } }
  when (route) {
    Route.Places -> PlacesPage(rememberPlaces(core), core.mapEngine, pictures, { open(Route.Place(it)) }, { open(Route.Map()) }, leave, search = core.listSearch)
    is Route.Place -> {
      val port = pagePort(core)
      val place = remember(core, route) { PlaceModel(scope, core.collections, port, core.mapServer, route.city) }
      // The dock's Search searches the place.
      val state by place.state.collectAsStateWithLifecycle()
      PlacePhotos(core, state.photos, open) { host ->
        PlaceScreen(state, host, { at: GeoPoint -> open(Route.Map(at)) }, leave)
      }
    }
    is Route.Map -> {
      val map = remember(core) { MapModel(scope, core.collections, core.timelines, core.appSettings, core.mapServer) }
      val main by model.state.collectAsStateWithLifecycle()
      // As a tab of the bar: on top while its tab is shown and no page lies over it.
      val tab = LocalTabRoot.current
      val onTop = if (tab != null) tab.isShown else main?.navigation?.pages?.lastOrNull()?.id == page
      val everywhere = { typed: String ->
        val policy = Policy(readOnly = core.appSettings.state.value.readOnly)
        model.navigate { now -> searchLibrary(core, now, policy, SearchStart.words(typed), SearchSpaces()) ?: now }
      }
      val state by map.state.collectAsStateWithLifecycle()
      PlacePhotos(core, state.photos.takeUnless { state.server.isOff }, open) { host ->
        MapPage(map, state, route.at, core.mapKit, pictures, host, onOpen, onTop, leave, search = core.listSearch, onSearchEverywhere = everywhere)
      }
    }
    else -> LaunchedEffect(page) { leave() }
  }
}

@Composable
private fun PlacePhotos(core: AppCore, state: PhotosState?, open: (Route) -> Unit, content: @Composable (PhotosHost) -> Unit) {
  val settings by core.appSettings.state.collectAsStateWithLifecycle()
  val photos = (state as? PhotosState.Shown)?.photos
  val host = rememberPlaceGrid(core.photoGrid, photos, settings.readOnly, core.accountKey(), core.selections) { scope, row ->
    core.viewer?.open(scope, row)
  }
  Box(Modifier.fillMaxSize()) {
    content(host)
    val selected = host.selection
    if (selected != null && photos != null) {
      val map = photos.scope is TimelineScope.Map
      val search = core.listSearch.open.collectAsStateWithLifecycle().value
      val field = listSearchRoom(map && search?.list == SearchedList.Map)
      val gap = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
      val selectionSearch = LocalSelectionSearch.current.takeUnless { map }
      key(selected) {
        CompositionLocalProvider(LocalSelectionSearch provides selectionSearch) {
          Box(Modifier.fillMaxSize().padding(bottom = field)) {
            PhotoActions(core, selected, Surface.of(photos.scope), photos.source::details, gap, open)
          }
        }
      }
    }
  }
}
