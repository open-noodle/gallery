package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import de.opennoodle.gallery.core.api.SavedSelection
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.feature.library.TrashActions
import kotlinx.serialization.json.Json
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.api.TagScope
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.library.DeviceAlbumsPage
import de.opennoodle.gallery.feature.library.ListPage
import de.opennoodle.gallery.feature.library.ListPageContext
import de.opennoodle.gallery.feature.library.ListPageModel
import de.opennoodle.gallery.feature.library.PagePictures
import de.opennoodle.gallery.feature.library.ShelfScope
import de.opennoodle.gallery.feature.library.ShelfTitle
import de.opennoodle.gallery.feature.memories.LocalMemoryStage
import de.opennoodle.gallery.feature.memories.MemoryRow
import de.opennoodle.gallery.feature.places.PlacesShelf
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.opennoodle.gallery.feature.library.TagsPage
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

/** Places: the map around the viewer's own photos, with the way to the map. */
@Composable
internal fun PlacesOnShelf(core: AppCore, scope: ShelfScope) {
  PlacesShelf(rememberPlaces(core), core.mapEngine, { scope.open(Route.Places) }, { scope.open(Route.Map()) }, Modifier.padding(top = 18.dp))
}

/** Today's memories and the way to all of them, where the user wants memories at all. */
@Composable
internal fun MemoriesOnShelf(core: AppCore, scope: ShelfScope) {
  val stage = LocalMemoryStage.current ?: return
  val memories = core.collections.memories
  val isOn by memories.isOn.collectAsStateWithLifecycle(false)
  val lane by memories.lane.collectAsStateWithLifecycle(null)
  if (!isOn) return
  LaunchedEffect(memories, scope) { scope.taps.collect { memories.again() } }
  ShelfTitle(tr(S.memories), Modifier.testTag("memories-shelf"), tr(S.all)) { scope.open(Route.Memories) }
  MemoryRow(lane.orEmpty(), stage)
}

/** The pages Library opens. [readOnly]: somebody else has the phone, and nothing is changed or selected from here. */
@Composable
internal fun LibraryDestination(route: Route, core: AppCore, readOnly: Boolean, open: (Route) -> Unit, leave: () -> Unit) {
  val facts by core.library.facts.collectAsStateWithLifecycle()
  when (route) {
    is Route.Photos -> {
      val model = rememberListPage(core, route.list.scope)
      // Its actions only where the server keeps a trash; what was synced into it shows either way.
      val trash = if (route.list == PhotoList.Trash && !readOnly && route.list.isOffered(facts.capabilities)) core.trash else null
      ListPage(route.list, model, { PagePictures.of(core.images, it) }, listContext(core, model, facts.isOnline, facts.trashDays, trash, readOnly, open), leave)
    }
    Route.DeviceAlbums ->
      DeviceAlbumsPage(core.library, core.device.access, core.libraryPictures, open, askAccess = { open(Route.DeviceIndex) }, onBack = leave, search = core.listSearch)
    is Route.Tags -> TagsPage(core.tags, route.path, core.libraryPictures, open, leave, search = core.listSearch)
    is Route.Tag -> {
      val model = rememberListPage(core, TagScope(route.path, route.ids).scope)
      ListPage(TagEntry.nameOf(route.path), model, { PagePictures.of(core.images, it) }, listContext(core, model, facts.isOnline, null, null, readOnly, open), leave, docked = true)
    }
    is Route.DeviceAlbum -> {
      val albums by core.library.deviceAlbums.collectAsStateWithLifecycle()
      val name = albums?.firstOrNull { it.id.volume == route.volume && it.id.bucketId == route.bucketId }?.name ?: tr(S.on_this_device)
      val model = rememberListPage(core, TimelineScope.DeviceAlbum(route.volume, route.bucketId))
      ListPage(name, model, { PagePictures.of(core.images, it) }, listContext(core, model, facts.isOnline, null, null, readOnly, open), leave)
    }
    else -> Unit
  }
}

/** A photo opens in the viewer over this list; a selection has the bar of the action matrix's row for the list. */
private fun listContext(
  core: AppCore, model: ListPageModel, isOnline: Boolean, trashDays: Int?, trash: TrashActions?, readOnly: Boolean, open: (Route) -> Unit,
) = ListPageContext(
  isOnline, trashDays, trash,
  open = { row -> core.viewer?.open(model.scope, row) },
  actions = if (readOnly) null else ({ selection ->
    PhotoActions(core, selection, Surface.of(model.scope), model::details, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(), open)
  }),
)

/** The list of [scope] while the page is there, with what was selected coming back after the process ended. */
@Composable
private fun rememberListPage(core: AppCore, scope: TimelineScope): ListPageModel {
  val work = rememberCoroutineScope()
  val port = pagePort(core)
  val kept = rememberSaveable(scope, saver = Saver<KeptSelection, String>({ it.model?.selection?.save()?.let { saved -> Json.encodeToString(saved) } ?: "" }, { KeptSelection(it) })) {
    KeptSelection("")
  }
  val model = remember(scope) {
    val restored = kept.text.takeIf { it.isNotEmpty() }?.let { runCatching { Json.decodeFromString<SavedSelection>(it) }.getOrNull() }
    ListPageModel(port, scope, work, core.accountKey(), core.selections, restored).also { kept.model = it }
  }
  DisposableEffect(model) { onDispose { model.close() } }
  return model
}

private class KeptSelection(val text: String) {
  var model: ListPageModel? = null
}
