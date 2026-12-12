package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.feature.places.EditLocation
import de.opennoodle.gallery.feature.places.LocationEdits
import de.opennoodle.gallery.feature.places.MapKit
import de.opennoodle.gallery.feature.places.MapModel
import de.opennoodle.gallery.feature.places.MapPage
import de.opennoodle.gallery.feature.places.MapServer
import de.opennoodle.gallery.feature.places.OpenPhoto
import de.opennoodle.gallery.feature.places.PlaceModel
import de.opennoodle.gallery.feature.places.PlacePage
import de.opennoodle.gallery.feature.places.PlacesModel
import de.opennoodle.gallery.feature.places.PlacesPage
import de.opennoodle.gallery.feature.places.PlainPhotos
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot

/** What the server says of maps. Of one whose features are not read yet nothing is said to be off. */
internal fun mapServer(facts: ServerFacts, link: ServerLink?): MapServer {
  val can = facts.capabilities()
  return MapServer(facts.config?.mapLightStyleUrl, facts.config?.mapDarkStyleUrl, can.loaded && Capability.Map !in can, link?.isAvailable == true)
}

/** For the Library's `PlacesShelf` (slice 20). */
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

/** Slice 24. */
@Composable
fun PlacesDestination(page: Int, route: Route, core: AppCore, model: MainViewModel, leave: () -> Unit) {
  val scope = rememberCoroutineScope()
  val pictures = core.placePictures
  fun open(to: Route) = model.navigate { it.push(to) }
  val onOpen: OpenPhoto? = remember(model) { OpenPhoto { photo, _ -> photo.remote?.let { open(Route.Asset(it)) } }.takeIf { Registry.canOpen(Route.Asset(RemoteId(0, 0))) } }
  val host = remember(core, onOpen) { PlainPhotos(pictures, core.images::covers, onOpen) }
  when (route) {
    Route.Places -> PlacesPage(rememberPlaces(core), core.mapEngine, pictures, { open(Route.Place(it)) }, { open(Route.Map()) }, leave, search = core.listSearch)
    is Route.Place -> {
      val port = pagePort(core)
      val place = remember(core, route) { PlaceModel(scope, core.collections, port, core.mapServer, route.city) }
      // The dock's Search searches the place (slice 21b).
      PlacePage(place, host, { at: GeoPoint -> open(Route.Map(at)) }, leave)
    }
    is Route.Map -> {
      val map = remember(core) { MapModel(scope, core.collections, core.timelines, core.appSettings, core.mapServer) }
      val main by model.state.collectAsStateWithLifecycle()
      // As a tab of the bar (spec 6): on top while its tab is shown and no page lies over it.
      val tab = LocalTabRoot.current
      val onTop = if (tab != null) tab.isShown else main?.navigation?.pages?.lastOrNull()?.id == page
      MapPage(map, route.at, core.mapKit, pictures, host, onOpen, onTop, leave)
    }
    else -> LaunchedEffect(page) { leave() }
  }
}
