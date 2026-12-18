package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.feature.library.CollectionsSection
import de.opennoodle.gallery.feature.library.CollectionsViews
import de.opennoodle.gallery.feature.library.FittedRows
import de.opennoodle.gallery.feature.library.SectionFrame
import de.opennoodle.gallery.feature.library.ShelfScope
import de.opennoodle.gallery.feature.library.PlainHeading
import de.opennoodle.gallery.feature.library.WidgetShapes
import de.opennoodle.gallery.feature.library.albumsWidget
import de.opennoodle.gallery.feature.library.spacesWidget
import de.opennoodle.gallery.feature.memories.LocalMemoryStage
import de.opennoodle.gallery.feature.memories.MemoriesLaidOut
import de.opennoodle.gallery.feature.people.PersonInPlace
import de.opennoodle.gallery.feature.places.PlacesGlance
import de.opennoodle.gallery.feature.places.PlacesGrid
import de.opennoodle.gallery.feature.places.PlacesGridWidget
import de.opennoodle.gallery.feature.places.PlacesMapWidget
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

// The Collections page's sections at the sizes besides their shelves (#1425; iOS `CollectionsWiring`): each keeps its shelf's heading
// and look and shows more as it grows. The shelves themselves, at the default sizes, are `librarySlots`'.

/** The sizes a section has besides its shelf's. */
private val CELL_SIZES = listOf(WidgetSize.Small, WidgetSize.Large, WidgetSize.ExtraLarge)

/** Every section's view at every size besides its shelf's. */
internal fun collectionsViews(core: AppCore): CollectionsViews = CollectionsViews().apply {
  for (size in CELL_SIZES) {
    register(CollectionsSection.Albums, size, albumsWidget(core.collections.albums, core.libraryPictures, size))
    register(CollectionsSection.Spaces, size, spacesWidget(core.collections.spaces, core.libraryPictures, size))
    register(CollectionsSection.People, size) { PeopleWidget(core, it, size) }
    register(CollectionsSection.Places, size) { PlacesWidget(core, it, size) }
    register(CollectionsSection.Memories, size) { MemoriesWidget(core, it, size) }
  }
}

/** People: a few faces small (2×1), more large (4×2), up to 12 big ones with names extra large (3×4); the shelf's heading. */
@Composable
private fun PeopleWidget(core: AppCore, scope: ShelfScope, size: WidgetSize) {
  val model = rememberPeopleShelf(core)
  val state by model.state.collectAsStateWithLifecycle()
  val shape = WidgetShapes.people(size)
  val shown = state.list.people.take(shape.columns * shape.rows)
  val all = { scope.open(Route.People) }
  SectionFrame(tr(S.people), "people-widget", all, heading = { PlainHeading(tr(S.people), "people-all", all) }) {
    FittedRows(shown.size, shape) { i, place -> PersonInPlace(shown[i], core.faces, state.rules.isOnline, { scope.open(Route.Person(it.id, it.space)) }, place) }
  }
}

/** Memories: one card small, three large, a 2×2 of larger cards extra large; the shelf's heading. */
@Composable
private fun MemoriesWidget(core: AppCore, scope: ShelfScope, size: WidgetSize) {
  val stage = LocalMemoryStage.current ?: return
  val memories = core.collections.memories
  val isOn by memories.isOn.collectAsStateWithLifecycle(false)
  val lane by memories.lane.collectAsStateWithLifecycle(null)
  if (!isOn) return
  val shape = WidgetShapes.memories(size)
  val shown = lane.orEmpty().take(shape.columns * shape.rows)
  SectionFrame(tr(S.memories), "memories-widget", { scope.open(Route.Memories) }) {
    MemoriesLaidOut(shown, stage) { count, card -> FittedRows(count, shape, WidgetShapes.MEMORY_GAP, item = card) }
  }
}

/** Places: the clustered map small; large and extra large a sideways grid of place cards, the most recent first. */
@Composable
private fun PlacesWidget(core: AppCore, scope: ShelfScope, size: WidgetSize) {
  val places = rememberPlaces(core)
  val state by places.state.collectAsStateWithLifecycle()
  val work = rememberCoroutineScope()
  val glance = remember(core) { PlacesGlance(work, core.collections, core.appSettings) }
  val toPlaces = { scope.open(Route.Places) }
  val toMap = { scope.open(Route.Map()) }
  if (size == WidgetSize.Small) {
    // The markers are read only where the map is drawn.
    val index by glance.index.collectAsStateWithLifecycle()
    PlacesMapWidget(state, index, core.mapEngine, core.placePictures, glance, toPlaces, toMap)
  } else PlacesGridWidget(state, core.placePictures, if (size == WidgetSize.Large) PlacesGrid.LARGE_ROWS else null, toPlaces, toMap) { scope.open(Route.Place(it)) }
}
