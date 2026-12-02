package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.library.DeviceAlbumsPage
import de.opennoodle.gallery.feature.library.ListPage
import de.opennoodle.gallery.feature.library.ListPageContext
import de.opennoodle.gallery.feature.library.ListPageModel
import de.opennoodle.gallery.feature.library.PagePictures
import de.opennoodle.gallery.feature.library.ShelfScope
import de.opennoodle.gallery.feature.library.isOffered
import de.opennoodle.gallery.feature.library.scope
import de.opennoodle.gallery.feature.people.PeopleShelf
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** The people shelf of Library: everybody, spaces' people too. A tap on the tab asks the server again. */
@Composable
internal fun PeopleOnShelf(core: AppCore, scope: ShelfScope) {
  val model = rememberPeopleShelf(core)
  LaunchedEffect(model, scope) { scope.taps.collect { model.retry() } }
  PeopleShelf(model, core.faces, { scope.open(Route.Person(it.id, it.space)) }, { scope.open(Route.People) }, face = if (scope.isWide) 96.dp else 76.dp)
}

/** The pages Library opens. [readOnly]: somebody else has the phone, and nothing is changed from here. */
@Composable
internal fun LibraryDestination(route: Route, core: AppCore, readOnly: Boolean, open: (Route) -> Unit, leave: () -> Unit) {
  val facts by core.library.facts.collectAsStateWithLifecycle()
  when (route) {
    is Route.Photos -> {
      // A link to the trash of a server without one.
      if (!route.list.isOffered(facts.capabilities) && facts.capabilities.loaded) return LaunchedEffect(route) { leave() }
      val model = remember(route) { ListPageModel(core.timelines, route.list.scope) }
      DisposableEffect(model) { onDispose { model.close() } }
      val trash = if (route.list == PhotoList.Trash && !readOnly) core.trash else null
      ListPage(route.list, model, { PagePictures.of(core.images, it) }, ListPageContext(facts.isOnline, facts.trashDays, trash), leave)
    }
    Route.DeviceAlbums ->
      DeviceAlbumsPage(core.library, core.device.access, core.libraryPictures, open, askAccess = { open(Route.DeviceIndex) }, onBack = leave)
    is Route.DeviceAlbum -> {
      val albums by core.library.deviceAlbums.collectAsStateWithLifecycle()
      val name = albums?.firstOrNull { it.id.volume == route.volume && it.id.bucketId == route.bucket }?.name ?: tr(S.on_this_device)
      val model = remember(route) { ListPageModel(core.timelines, TimelineScope.DeviceAlbum(route.volume, route.bucket)) }
      DisposableEffect(model) { onDispose { model.close() } }
      ListPage(name, model, { PagePictures.of(core.images, it) }, ListPageContext(facts.isOnline), leave)
    }
    else -> Unit
  }
}
