package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.ui.design.components.coverShadeBrush
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import java.text.NumberFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.components.LibraryRowItem
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.LocalPolicy
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.shell.TabTap
import de.opennoodle.gallery.ui.design.shell.foldsDock
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.Flow

/** What a shelf of another slice is given. [taps]: of the Library tab, after which a server list is asked again. */
@Stable
class ShelfScope(val isWide: Boolean, val taps: Flow<TabTap>, val open: (Route) -> Unit)

/** A shelf of another feature. It draws nothing at all where it has nothing to show: empty sections are hidden. */
fun interface LibraryShelf {
  @Composable
  fun Shelf(scope: ShelfScope)
}

/**
 * What later slices put into Library, each in its place. Null: not built yet, and nothing shows. [rows] are the quiet group, in
 * their order; [pins] say what they know of their own pages in the pinned row.
 */
class LibrarySlots(
  val albums: LibraryShelf? = null,
  val spaces: LibraryShelf? = null,
  val people: LibraryShelf? = null,
  val places: LibraryShelf? = null,
  val tags: LibraryShelf? = null,
  val memories: LibraryShelf? = null,
  val rows: List<LibraryRows> = emptyList(),
  val pins: List<PinFaces> = emptyList(),
)

/** The Library tab: shelves under a pinned row. */
fun libraryTab(model: () -> LibraryModel, pictures: () -> LibraryPictures, slots: () -> LibrarySlots) =
  TabPage(Tab.Library) { host -> LibraryPage(host, model(), pictures(), slots()) }

@Composable
fun LibraryPage(host: TabHost, model: LibraryModel, pictures: LibraryPictures, slots: LibrarySlots, modifier: Modifier = Modifier) {
  val list = rememberLazyListState()
  val facts by model.facts.collectAsStateWithLifecycle()
  LaunchedEffect(host, list) { host.taps.collect { if (it.again) list.animateScrollToItem(0) } }
  // Its own width from layout, not a subcomposition: the whole page is composed in one pass. A phone is composed once.
  var wide by remember { mutableStateOf(false) }
  val density = LocalDensity.current
  Box(modifier.fillMaxSize().testTag("page:${host.tab}").onSizeChanged { wide = with(density) { it.width.toDp() } >= WIDE }) {
    val scope = remember(wide, host) { ShelfScope(wide, host.taps, host::open) }
    val lead = leadShelf(host.tabs, facts.capabilities)?.let { if (it == Tab.Albums) slots.albums else slots.spaces }
    LazyColumn(
      Modifier.fillMaxSize().foldsDock(host.dock, list).testTag("library"), list, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      item("top") { Spacer(Modifier.height(host.room.top)) }
      item("pinned") { Column(Modifier.widthIn(max = MOST_WIDE)) { PinnedRow(model, pictures, slots.pins, host::open, wide) } }
      if (lead != null) item("lead") { Column(Modifier.widthIn(max = MOST_WIDE)) { lead.Shelf(scope) } }
      item("quick") { Box(Modifier.widthIn(max = MOST_WIDE)) { QuickTiles(model, pictures, host::open, wide) } }
      slots.people?.let { people -> item("people") { Column(Modifier.widthIn(max = MOST_WIDE).padding(top = 18.dp)) { people.Shelf(scope) } } }
      slots.places?.let { places -> item("places") { Column(Modifier.widthIn(max = MOST_WIDE)) { places.Shelf(scope) } } }
      slots.tags?.let { tags -> item("tags") { Column(Modifier.widthIn(max = MOST_WIDE)) { tags.Shelf(scope) } } }
      slots.memories?.let { memories -> item("memories") { Column(Modifier.widthIn(max = MOST_WIDE)) { memories.Shelf(scope) } } }
      // A page that is a place of the bar is not repeated here (iOS `LibraryRow.shown`).
      item("quiet") { QuietGroup(slots.rows, facts.isOnline, host.tabs.mapNotNullTo(HashSet()) { it.route }, host::open) }
      item("bottom") { Spacer(Modifier.height(host.room.bottom).testTag("bottom")) }
    }
  }
}

/** As the iOS app's tiles: room for a name over two lines and the count under it. */
private val QUICK_HEIGHT = 104.dp

/**
 * Collections as a page of the stack, where the user took it out of the bar: the account sheet leads here. [tabs]: the
 * bar's, whose places it does not repeat.
 */
@Composable
fun CollectionsPage(
  model: LibraryModel, pictures: LibraryPictures, slots: LibrarySlots, tabs: List<Tab>, onOpen: (Route) -> Unit, onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current.density
  val open by rememberUpdatedState(onOpen)
  val host = remember { TabHost(Tab.Library, DockFold(density)) { open(it) } }
  val top = largePageTop()
  val bottom = largePageBottom()
  val policy = LocalPolicy.current
  SideEffect {
    host.room = ShellRoom(top, bottom)
    host.isShown = true
    host.tabs = tabs
    host.policy = policy
  }
  LargePage(tr(S.collections), onBack, modifier.testTag("collections-page")) { LibraryPage(host, model, pictures, slots) }
}

/** Where a window is wide enough for larger cards. */
private val WIDE = 600.dp
private val MOST_WIDE = 1100.dp

/** Title of a shelf, the same height with and without its action, so that every shelf hangs the same way. */
@Composable
fun ShelfTitle(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
  Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    if (action != null) QuietButton(action, "shelf-action:$title", onClick = onAction)
  }
}

/** Favorites, Videos, Recently added: each where it has photos, a block of its size while that is not known. */
@Composable
private fun QuickTiles(model: LibraryModel, pictures: LibraryPictures, open: (Route) -> Unit, wide: Boolean) {
  val summaries = quickLists.map { it to model.summary(it).collectAsStateWithLifecycle().value }
  // Known, and none has photos: the row goes, as an empty shelf.
  if (summaries.all { it.second?.isEmpty == true }) return
  val height = QUICK_HEIGHT
  // Large text does not fit three abreast: one under the other then, each as wide as the page.
  val stacked = LocalDensity.current.fontScale >= 1.5f && !wide
  @Composable
  fun tiles(each: Modifier) {
    for ((list, summary) in summaries) {
      when {
        summary == null -> Placeholder(each.height(height).clip(MaterialTheme.shapes.medium))
        summary.isEmpty -> Unit
        else -> QuickTile(list, summary, pictures, each.height(height)) { open(Route.Photos(list)) }
      }
    }
  }
  val modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 20.dp).testTag("quick")
  if (stacked) Column(modifier, Arrangement.spacedBy(10.dp)) { tiles(Modifier.fillMaxWidth()) }
  else Row(modifier, Arrangement.spacedBy(10.dp)) { tiles(Modifier.weight(1f)) }
}

@Composable
private fun QuickTile(list: PhotoList, summary: ListSummary, pictures: LibraryPictures, modifier: Modifier, onOpen: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val label = tr(list.title)
  val said = "$label, ${tr(S.items_count, "count" to summary.count)}"
  Box(
    modifier.testTag("quick:${list.name}").pressed(source, Press.Card).focusRing(source, MaterialTheme.shapes.medium).clip(MaterialTheme.shapes.medium)
      .clickable(source, null, role = Role.Button, onClick = onOpen).clearAndSetSemantics {
        contentDescription = said
        role = Role.Button
      },
  ) {
    Cover(summary.cover, pictures, Modifier.fillMaxSize())
    // Shaded towards the bottom in the cover's own colour, so that it reads as part of the photo.
    Box(Modifier.fillMaxSize().background(coverShadeBrush(summary.color)))
    // No icon: three abreast leave a word no room beside one.
    Column(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 10.dp, bottom = 10.dp)) {
      Text(label, color = OnPhoto.content, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(
        NumberFormat.getIntegerInstance(LocalStrings.current.locale.locale).format(summary.count), Modifier.testTag("quick-count:${list.name}"),
        color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1,
      )
    }
  }
}

/** Archive, the trash, links, partners, the phone's albums and what later slices add: one quiet group. */
@Composable
private fun QuietGroup(all: List<LibraryRows>, isOnline: Boolean, inBar: Set<Route>, open: (Route) -> Unit) {
  val rows = all.flatMap { it.rows() }.filter { it.route !in inBar }
  if (rows.isEmpty()) return
  Group(Modifier.padding(start = 14.dp, end = 14.dp, top = 30.dp, bottom = 8.dp).widthIn(max = 720.dp).testTag("quiet")) {
    for (row in rows) LibraryRowItem(row, open, isOnline = isOnline)
  }
}
