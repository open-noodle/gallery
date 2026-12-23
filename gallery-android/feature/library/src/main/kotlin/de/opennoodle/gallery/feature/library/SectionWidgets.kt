package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.grid.TileFit
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.timeline.SpaceColors
import kotlinx.coroutines.flow.Flow

// A section at the sizes besides its shelf (#1425; iOS `SectionWidget`, `WidgetTiles`): the shelf's own heading over as many of its
// items as the size holds, on the page's background with the shelf's type and corners. A bigger size shows more, or bigger, items,
// and the items share the place they are given (`TileFit`), so that no size leaves a blank place where an item would fit.

/** One thing a section widget shows: drawn by [draw] in the place it gets, opened by [onOpen], said by TalkBack as [said]. */
class WidgetItem(val key: Any, val tag: String, val said: String, val onOpen: () -> Unit, val draw: @Composable (Modifier) -> Unit)

/**
 * How a section's items share its widget at one size: at most [columns] × [rows], each best at [aspect]; covers [stretch], faces not.
 * [largest]: the largest a kept item is drawn, as a width at [aspect] (null: no cap; `TileFit`).
 */
data class TileShape(val columns: Int, val rows: Int, val aspect: Double, val stretch: Boolean, val largest: Double? = null)

/** The space between a widget's items. */
private val ITEM_GAP = 12.dp

/**
 * A section as a widget: the shelf's heading ([title], its "All" as [onAll]; [heading] where the shelf draws its own) on the page's
 * background, and under it [content] filling the rest.
 */
@Composable
fun SectionFrame(title: String, tag: String, onAll: (() -> Unit)?, heading: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
  Column(Modifier.fillMaxSize().testTag(tag)) {
    // The cell stands 14 in from the page's edge; the heading stays where the shelf's is, 20 in.
    if (heading != null) heading() else ShelfTitle(title, action = onAll?.let { tr(S.all) }, start = 6.dp, top = 0.dp) { onAll?.invoke() }
    Box(Modifier.weight(1f).fillMaxWidth()) { content() }
  }
}

/**
 * [count] items in the rows [shape] fits them to in the place given (`TileFit`), [gap] apart: [item] draws the item of an index in its
 * place. Kept shapes stand in places as wide as the fullest row's, centred in them, so that a row with room to spare above and below
 * sits in the middle of the card rather than at its top; stretched ones share their row.
 */
@Composable
fun FittedRows(count: Int, shape: TileShape, gap: androidx.compose.ui.unit.Dp = ITEM_GAP, item: @Composable (Int, Modifier) -> Unit) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val rows = TileFit.rows(count, shape.columns, shape.rows, maxWidth.value.toDouble(), maxHeight.value.toDouble(), gap.value.toDouble(), shape.aspect, shape.stretch, shape.largest)
    val across = rows.maxOrNull() ?: 1
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(gap)) {
      var at = 0
      for (k in rows) {
        val first = at
        at += k
        Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(gap)) {
          for (i in first until first + k) {
            Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
              item(i, if (shape.stretch) Modifier.fillMaxSize() else Modifier.aspectRatio(shape.aspect.toFloat(), matchHeightConstraintsFirst = true))
            }
          }
          if (!shape.stretch) repeat(across - k) { Box(Modifier.weight(1f)) }
        }
      }
    }
  }
}

/** A section as a widget whose items are [items]; [empty] where there are none. */
@Composable
fun SectionWidget(title: String, tag: String, items: List<WidgetItem>, shape: TileShape, onAll: (() -> Unit)?, empty: @Composable () -> Unit = {}) {
  SectionFrame(title, tag, onAll) {
    if (items.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) { empty() }
    else FittedRows(items.size, shape) { i, place -> Item(items[i], place) }
  }
}

@Composable
private fun Item(item: WidgetItem, modifier: Modifier) {
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.medium
  Box(
    modifier.testTag(item.tag).pressed(source, Press.Card).focusRing(source, shape)
      .clickable(source, null, role = Role.Button, onClick = item.onOpen)
      .clearAndSetSemantics {
        contentDescription = item.said
        role = Role.Button
      },
  ) { item.draw(Modifier.fillMaxSize()) }
}

/** A cover with its name and a second line under it, as the albums shelf draws an album. */
@Composable
fun CaptionedCover(name: String, line: String, modifier: Modifier, cover: @Composable (Modifier) -> Unit) {
  Column(modifier) {
    cover(Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium))
    Text(name, Modifier.padding(start = 4.dp, top = 6.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(line, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
  }
}

/** How many items each section's widget shows at a size, and their shape (iOS `CollectionsWiring`'s numbers). */
object WidgetShapes {
  /** Small 2×1, large 3×2, extra large up to 12 (3×4); each filling its share of the place. */
  fun albums(size: WidgetSize) = when (size) {
    WidgetSize.Small -> TileShape(2, 1, 1.3, true)
    WidgetSize.Large -> TileShape(3, 2, 1.3, true)
    else -> TileShape(3, 4, .8, true)
  }

  /** One card small, two side by side large, up to three wide ones extra large. */
  fun spaces(size: WidgetSize) = when (size) {
    WidgetSize.Small -> TileShape(1, 1, 1.4, true)
    WidgetSize.Large -> TileShape(2, 1, 1.4, true)
    else -> TileShape(1, 3, 1.9, true)
  }

  /** A few faces small (2×1), more large (4×2), up to 12 big ones extra large (3×4); none past its largest (`PersonInPlace`). */
  fun people(size: WidgetSize) = when (size) {
    WidgetSize.Small -> TileShape(2, 1, .8, false, PERSON_LARGEST)
    WidgetSize.Large -> TileShape(4, 2, .8, false, PERSON_LARGEST)
    else -> TileShape(3, 4, .8, false, PERSON_LARGEST)
  }

  /**
   * A face at its largest with its name (`PersonInPlace`: 160, and 24 under it) as the width of a place of 0.8, the width `TileFit`
   * compares: past it, a place draws the face no larger.
   */
  const val PERSON_LARGEST = (160.0 + 24.0) * .8

  /** One card small, three large, a 2×2 extra large: the lane's cards (154 wide over 204 of picture) filling the place, 10 apart. */
  fun memories(size: WidgetSize) = when (size) {
    WidgetSize.Small -> TileShape(1, 1, MEMORY_CARD, true)
    WidgetSize.Large -> TileShape(3, 1, MEMORY_CARD, true)
    else -> TileShape(2, 2, MEMORY_CARD, true)
  }

  /** The memory lane's gap between cards. */
  val MEMORY_GAP = 10.dp

  private const val MEMORY_CARD = 154.0 / 204.0
}

/** The people shelf's own heading, as its widgets keep it: its type without the bold of the others, and All. */
@Composable
fun PlainHeading(title: String, allTag: String, onAll: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(start = 6.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    de.opennoodle.gallery.ui.design.components.QuietButton(tr(S.all), allTag, onClick = onAll)
  }
}

/** The albums at a size: the latest of them, as the shelf draws them. Small 2×1, large 3×2, extra large up to 12 (3×4). */
fun albumsWidget(albums: Flow<List<Album>>, pictures: LibraryPictures, size: WidgetSize, all: Route? = null): LibraryShelf = LibraryShelf { scope ->
  val known by albums.collectAsStateWithLifecycle(emptyList())
  val shape = WidgetShapes.albums(size)
  val items = known.take(shape.columns * shape.rows).map { album ->
    val count = tr(S.items_count, "count" to album.photos)
    WidgetItem(album.id, "album:${album.id}", "${album.name}, $count", { scope.open(Route.Album(album.id)) }) { place ->
      CaptionedCover(album.name, count, place) { Cover(album.cover, pictures, it) }
    }
  }
  SectionWidget(tr(S.albums), "albums-widget", items, shape, all?.let { route -> { scope.open(route) } })
}

/** The spaces at a size: one card small, two side by side large, up to three wide ones extra large; each as the shelf's card. */
fun spacesWidget(spaces: Flow<List<Space>>, pictures: LibraryPictures, size: WidgetSize, all: Route? = null): LibraryShelf = LibraryShelf { scope ->
  val known by spaces.collectAsStateWithLifecycle(emptyList())
  val shape = WidgetShapes.spaces(size)
  val items = known.take(shape.columns * shape.rows).map { space ->
    val count = tr(S.items_count, "count" to space.photos)
    WidgetItem(space.id, "space:${space.id}", "${space.name}, $count", { scope.open(Route.Space(space.id)) }) { place ->
      Box(place.clip(MaterialTheme.shapes.medium)) {
        Cover(space.cover ?: space.recent.firstOrNull(), pictures, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.25f to Color.Transparent, 1f to OnPhoto.scrim)))
        Row(Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.padding(end = 8.dp).background(OnPhoto.content, CircleShape).padding(2.dp).background(Color(SpaceColors.of(space.color)), CircleShape).padding(3.5.dp))
          Column {
            Text(space.name, color = OnPhoto.content, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(count, color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
          }
        }
      }
    }
  }
  SectionWidget(tr(S.spaces), "spaces-widget", items, shape, all?.let { route -> { scope.open(route) } })
}
