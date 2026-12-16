package de.opennoodle.gallery.feature.library

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.grid.AddRow
import de.opennoodle.gallery.ui.design.grid.SizePill
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.design.grid.EditHeading
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import kotlinx.coroutines.launch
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
  val memories: LibraryShelf? = null,
  val rows: List<LibraryRows> = emptyList(),
  val pins: List<PinFaces> = emptyList(),
  /** The sections' views at the sizes besides today's shelves (#1425), as the app registers them. */
  val views: CollectionsViews = CollectionsViews(),
  /** Where a photo of a pin's mosaic opens (the viewer over the page); null: the pin's page instead. */
  val openPhoto: OpenPinPhoto? = null,
)

/** The Library tab: shelves under a pinned row. */
fun libraryTab(model: () -> LibraryModel, pictures: () -> LibraryPictures, slots: () -> LibrarySlots) =
  TabPage(Tab.Library) { host -> LibraryPage(host, model(), pictures(), slots()) }

@Composable
fun LibraryPage(host: TabHost, model: LibraryModel, pictures: LibraryPictures, slots: LibrarySlots, modifier: Modifier = Modifier) {
  val list = rememberLazyListState()
  val facts by model.facts.collectAsStateWithLifecycle()
  val layout by model.layout.collectAsStateWithLifecycle()
  val pins by model.pins.collectAsStateWithLifecycle()
  LaunchedEffect(host, list) { host.taps.collect { if (it.again) list.animateScrollToItem(0) } }
  // Its own width from layout, not a subcomposition: the whole page is composed in one pass. A phone is composed once.
  var width by remember { mutableStateOf(0.dp) }
  val wide = width >= WIDE
  val density = LocalDensity.current
  // What each pin shows; a pin whose page is not here has none, and is drawn neither in the row nor on the page.
  val sources = remember(model, slots.pins) { listOf(OwnPins(model)) + slots.pins }
  val faces = pins.mapNotNull { route -> key(route) { sources.firstNotNullOfOrNull { it.face(route) } }?.let { route to it } }
  val shown = faces.mapTo(HashSet()) { model.text(it.first) }
  val tabs = host.tabs
  SideEffect {
    model.seeBar(tabs)
    model.seePins(shown)
  }
  // facts: Spaces where the server has them, read on every draw.
  val context = remember(layout, tabs, shown, pins, facts) { model.layoutContext(tabs, shown) }
  Box(modifier.fillMaxSize().testTag("page:${host.tab}").onSizeChanged { width = with(density) { it.width.toDp() } }) {
    val scope = remember(wide, host) { ShelfScope(wide, host.taps, host::open) }
    val row = layout.rowPins(context).toHashSet()
    val rowFaces = faces.filter { model.text(it.first) in row }
    // Every pin has a widget of its own: no row (but for the "+" while nothing is pinned at all).
    val allPlaced = row.isEmpty() && pins.isNotEmpty()
    val pinned = LibraryShelf { shelf -> PinnedRow(model, pictures, sources, rowFaces, allPlaced, shelf.open, shelf.isWide) }
    val pinnedLarge = LibraryShelf { shelf -> PinnedRow(model, pictures, sources, rowFaces, allPlaced, shelf.open, shelf.isWide, large = true) }
    val views = libraryViews(model, pictures, slots, pinned, pinnedLarge)
    // Edit mode (#1425): entered from a widget's menu or the Edit page button, left by Done, back, or a tap beside the widgets.
    var editing by rememberSaveable { mutableStateOf(false) }
    val toasts = remember { SnackbarHostState() }
    val work = rememberCoroutineScope()
    var announcement by remember { mutableStateOf("") }
    val strings = LocalStrings.current
    val undo = tr(S.undo)
    val faceOf = faces.associate { (route, face) -> model.text(route) to face }
    val names: (CollectionsWidgetId) -> String = { id ->
      when (id) {
        is CollectionsWidgetId.Section -> strings.get(COLLECTIONS_KEYS[id.grid.name] ?: S.library_pinned)
        is CollectionsWidgetId.Pin -> faceOf[id.text]?.label ?: strings.get(S.library_pinned)
      }
    }
    var sizing by remember { mutableStateOf<String?>(null) }
    // Where the page shows its content, in the window: a widget carried near its top or bottom edge scrolls the page.
    var viewport by remember { mutableStateOf(Rect.Zero) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHaptics.current
    val edit = CollectionsEdit(
      editing, { editing = it }, list, { announcement = it },
      { text, undoIt ->
        work.launch {
          toasts.currentSnackbarData?.dismiss()
          if (toasts.showSnackbar(text, undo, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) undoIt()
        }
      },
      onSizing = { sizing = it },
      viewport = viewport,
    )
    OnBack(BackLayer.Editing, editing) { editing = false }
    LazyColumn(
      Modifier.fillMaxSize().onGloballyPositioned {
        val b = it.boundsInRoot()
        // Below the header and above the dock, which the content scrolls under.
        viewport = with(density) { Rect(b.left, b.top + host.room.top.toPx(), b.right, b.bottom - host.room.bottom.toPx()) }
      }.foldsDock(host.dock, list).testTag("library"), list, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      item("top") { Spacer(Modifier.height(host.room.top)) }
      item("grid") {
        Box(Modifier.widthIn(max = MOST_WIDE).fillMaxWidth()) {
          EditableCollectionsGrid(model, layout, context, edit, minOf(width, MOST_WIDE), names) { id, size ->
            when (id) {
              is CollectionsWidgetId.Section -> (views.view(id.section, size) ?: views.view(id.section, CollectionsCatalogue.widget(id.section).defaultSize))?.Shelf(scope)
              is CollectionsWidgetId.Pin -> {
                val route = Pins.read(listOf(id.text)).firstOrNull()
                PinWidget(route, faceOf[id.text], model, pictures, size, { route?.let(scope.open) }, slots.openPhoto)
              }
            }
          }
        }
      }
      if (editing) item("edit-foot") {
        Column(Modifier.widthIn(max = MOST_WIDE).fillMaxWidth()) {
          // Something more to pin, as the row's "+" (iOS: the header's + in edit mode); it lands where pinning puts it.
          val candidates = sources.flatMap { it.candidates() }.filter { it.first !in pins }
          if (candidates.isNotEmpty() && pins.size < Pins.MOST) {
            Column(Modifier.padding(horizontal = 14.dp)) {
              Group { AddRow(tr(S.library_pin_something), "collections-pin-something", LibraryIcons.Pin, dim = false, primary = true, onAdd = { adding = true }) }
            }
          }
          if (adding && candidates.isNotEmpty()) {
            PinSheet(candidates, sources, pictures, { adding = false }) { route ->
              adding = false
              haptics.play(Haptic.Tick)
              // Undone by its toast, as edit mode's other changes are (iOS: a step of the page's undo).
              val name = candidates.firstOrNull { it.first == route }?.second.orEmpty()
              model.pinUndoably(route)?.let { undoIt -> edit.toast(strings.get(S.library_pinned_toast, "name" to name), undoIt) }
            }
          } else if (adding) {
            adding = false
          }
          // Pins of the row onto the page, each as a tile after the Pinned row.
          val row = layout.rowPins(context).filter { it in faceOf }
          if (row.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 14.dp)) {
              EditHeading(tr(S.library_place_on_page))
              Group {
                for (text in row) AddRow(faceOf.getValue(text).label, "collections-place-$text", null, false, {
                  val at = layout.drawn(context).indexOfFirst { it.id == CollectionsWidgetId.Section(CollectionsSection.Pinned) } + 1
                  model.setLayout(layout.place(text, at, context))
                })
              }
            }
          }
          CollectionsEditFoot(model, layout, context, names, edit)
          Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.End) { QuietButton(tr(S.done), "collections-done") { editing = false } }
        }
      }
      // A page that is a place of the bar is not repeated here (iOS `LibraryRow.shown`).
      item("quiet") { QuietGroup(slots.rows, facts.isOnline, host.tabs.mapNotNullTo(HashSet()) { it.route }, host::open) }
      if (!editing) item("edit") {
        Row(Modifier.widthIn(max = MOST_WIDE).fillMaxWidth().padding(horizontal = 16.dp), Arrangement.End) {
          QuietButton(tr(S.library_edit_page), "collections-edit") { editing = true }
        }
      }
      item("bottom") { Spacer(Modifier.height(host.room.bottom).testTag("bottom")) }
    }
    ToastHost(toasts, Modifier.align(Alignment.BottomCenter).padding(bottom = host.room.bottom))
    // While a handle is dragged, the size it will be (Filters' pill), over the dock.
    sizing?.let { SizePill(it, collectionsWords(strings), Modifier.align(Alignment.BottomCenter).padding(bottom = host.room.bottom + 8.dp)) }
    // TalkBack hears where a widget went.
    Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announcement })
  }
}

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
fun ShelfTitle(title: String, modifier: Modifier = Modifier, action: String? = null, start: Dp = 20.dp, top: Dp = 18.dp, onAction: () -> Unit = {}) {
  Row(modifier.fillMaxWidth().padding(start = start, end = 8.dp, top = top, bottom = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    if (action != null) QuietButton(action, "shelf-action:$title", onClick = onAction)
  }
}

/** A list as a tile: its cover, its name and how many, on one line each. */
@Composable
internal fun QuickTile(list: PhotoList, summary: ListSummary, pictures: LibraryPictures, modifier: Modifier, onOpen: () -> Unit) {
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
      Text(label, color = OnPhoto.content, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
