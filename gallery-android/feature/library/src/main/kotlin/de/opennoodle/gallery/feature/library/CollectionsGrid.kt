package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.grid.GridColumns
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.ui.design.grid.GridSpacingDp
import de.opennoodle.gallery.ui.design.grid.SpacedWidgetGrid

// The Collections page's widgets on the shared grid (#1425), as `libraryLayout` arranges them; iOS `CollectionsGrid`. A section draws the
// view registered for its size (else its default size's); the untouched page is every section at its default size, a band that wraps
// today's shelf and is as tall as it draws, one under the other with nothing between, but for Favorites, Videos and Recently added,
// three tiles side by side where the quick row stood: today's page.

/** The page's grid: the Filters page's cell and gap, the shelves' 14 at the sides, and the quick row's 20 above a row of cards. */
internal object CollectionsGridNumbers {
  val CELL = 64.dp
  val GAP = 8.dp
  val INSET = 14.dp
  /** Above a row of cards that starts the grid or follows a band: a card brings no space of its own, a shelf does. */
  val LEAD = 20.dp
  /** From this much text, two columns of twice the width (the Filters page's rule). */
  const val LARGE_TEXT = 1.5f

  /** A row of the grid: 64, growing with the text so that the cards' words fit. */
  @Composable
  fun cell(): Dp = CELL * LocalDensity.current.fontScale.coerceIn(1f, 2f)

  /** How many columns a grid [width] wide has. */
  @Composable
  fun columns(width: Dp): Int = GridColumns.columns((width - INSET * 2).value.toDouble(), GAP.value.toDouble(), LocalDensity.current.fontScale >= LARGE_TEXT)
}

/**
 * The Collections page's widgets, [width] wide, against [context]: each section by [views] at the size it is drawn at, and each pin
 * placed on the page by [pin].
 */
@Composable
internal fun CollectionsGrid(
  layout: CollectionsLayout,
  context: CollectionsContext,
  views: CollectionsViews,
  scope: ShelfScope,
  width: Dp,
  pin: @Composable (String, WidgetSize) -> Unit,
) {
  val columns = CollectionsGridNumbers.columns(width)
  val isShown = layout.isShown(context)
  val drawn = layout.grid.inPackedOrder(columns, isShown).drawn(isShown)
  val packed = CollectionsLayout.pack(drawn, columns)
  val spacing = GridSpacingDp(CollectionsGridNumbers.cell(), CollectionsGridNumbers.GAP, 0.dp, CollectionsGridNumbers.LEAD, CollectionsGridNumbers.INSET)
  SpacedWidgetGrid(packed, columns, spacing, "collections") { p ->
    // A band stacks what its shelf draws, as the page's column did; a cell fills its place.
    val widget: @Composable () -> Unit = {
      when (val id = p.id) {
        is CollectionsWidgetId.Section -> {
          val section = id.section
          (views.view(section, p.size) ?: views.view(section, CollectionsCatalogue.widget(section).defaultSize))?.Shelf(scope)
        }
        is CollectionsWidgetId.Pin -> pin(id.text, p.size)
      }
    }
    if (p.isBand) Column(Modifier.testTag("collections-${p.id.wire}")) { widget() }
    else Box(Modifier.fillMaxSize().testTag("collections-${p.id.wire}")) { widget() }
  }
}

/**
 * The views the Library draws itself, and today's shelves of [slots] at their default sizes: what the untouched page shows. The app's
 * registered views ([LibrarySlots.views]) come over these.
 */
internal fun libraryViews(model: LibraryModel, pictures: LibraryPictures, slots: LibrarySlots, pinned: LibraryShelf, pinnedLarge: LibraryShelf = pinned): CollectionsViews {
  val views = CollectionsViews().register(CollectionsSection.Pinned, WidgetSize.Row, pinned).register(CollectionsSection.Pinned, WidgetSize.Medium, pinnedLarge)
  slots.albums?.let { views.register(CollectionsSection.Albums, WidgetSize.Medium, it) }
  slots.spaces?.let { views.register(CollectionsSection.Spaces, WidgetSize.Medium, it) }
  // People stood 18 below what came before it.
  slots.people?.let { people -> views.register(CollectionsSection.People, WidgetSize.Medium) { Column(Modifier.padding(top = 18.dp)) { people.Shelf(it) } } }
  slots.places?.let { views.register(CollectionsSection.Places, WidgetSize.Medium, it) }
  slots.memories?.let { views.register(CollectionsSection.Memories, WidgetSize.Medium, it) }
  // A list is today's quick tile at tile size; bigger, it is the pin widget of its page (iOS), a mosaic at medium.
  val own = OwnPins(model)
  for ((section, list) in QUICK_SECTIONS) for (size in CollectionsCatalogue.widget(section).sizes) {
    val route = Route.Photos(list)
    views.register(section, size) { scope ->
      if (size == WidgetSize.Tile) QuickListTile(model, list, pictures) { scope.open(route) }
      else PinWidget(route, own.face(route), model, pictures, size, { scope.open(route) }, slots.openPhoto)
    }
  }
  return views + slots.views
}

/** Favorites, Videos and Recently added: a section each. */
internal val QUICK_SECTIONS = listOf(
  CollectionsSection.Favorites to PhotoList.Favorites,
  CollectionsSection.Videos to PhotoList.Videos,
  CollectionsSection.RecentlyAdded to PhotoList.RecentlyAdded,
)

/**
 * A list at tile size: today's quick tile, its cover with its name and count over it, drawn even while the list is empty so that the
 * page keeps no blank place; a block of its size while the list is not known.
 */
@Composable
internal fun QuickListTile(model: LibraryModel, list: PhotoList, pictures: LibraryPictures, onOpen: () -> Unit) {
  val summary by model.summary(list).collectAsStateWithLifecycle()
  val now = summary
  if (now == null) Placeholder(Modifier.fillMaxSize().clip(MaterialTheme.shapes.medium).testTag("quick-block:${list.name}"))
  else QuickTile(list, now, pictures, Modifier.fillMaxSize(), onOpen)
}
