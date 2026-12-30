package de.opennoodle.gallery.feature.collections

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.timeline.AppGridWords
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.GridSelection
import de.opennoodle.gallery.ui.timeline.GridStyle
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.MarkRules
import de.opennoodle.gallery.ui.timeline.OpeningLevel
import de.opennoodle.gallery.ui.timeline.SelectionOnGrid
import de.opennoodle.gallery.ui.timeline.Timeline
import de.opennoodle.gallery.ui.timeline.TimelineOptions
import de.opennoodle.gallery.ui.timeline.overview.OverviewRoom
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewIndex
import de.opennoodle.gallery.ui.timeline.rememberFactsLoader
import de.opennoodle.gallery.ui.timeline.rememberTimeOnScreen
import de.opennoodle.gallery.ui.timeline.rememberTimelineState
import kotlinx.coroutines.flow.StateFlow

/**
 * The photos of a page of an album or a space. [snapshot] is never empty. [selection] is null where nothing may be selected; [top] and
 * [bottom] are covered by the page's bars. Years, Months and All are the page's own ([overview]): only Photos shares its grouping.
 */
@Stable
class GridPage(
  val source: TimelineSource,
  val snapshot: IndexSnapshot,
  val selection: Selection?,
  val overview: OverviewState,
  val onOpen: (RowKey) -> Unit,
  val top: Dp,
  val bottom: Dp,
  /** Where the grid says how far it has scrolled, for a page that opens on its cover. */
  val scroll: PageScroll? = null,
  /** The grid begins lower than the window does, so none of it lies under the status bar. */
  val isBelowBar: Boolean = false,
)

/** How far the photos of a page have scrolled from their top, in pixels, and the time on screen. Snapshot state. */
@Stable
class PageScroll {
  var y by mutableFloatStateOf(0f)
  var time by mutableStateOf<String?>(null)
}

/** Draws [GridPage]: the timeline's grid in the app, something plainer in tests. [header] scrolls with the photos, above them. */
@Stable
fun interface PhotoGrid {
  @Composable
  fun Photos(page: GridPage, header: @Composable () -> Unit)

  /** The density the photos will come at: what a page draws its squares at while they load. */
  fun level(): Int = OpeningLevel.of(null) ?: Levels.START
}

/**
 * The density a page's grid opens at: the one last settled on in any grid while the app runs, or else the one kept in the
 * settings, or else what "tiles per row" means (with only that, albums and spaces opened far out after Photos
 * had been zoomed in).
 */
fun openingLevel(settings: PhotoGridSettings): Int = OpeningLevel.of(settings.density)?.coerceIn(0, Levels.last) ?: Levels.of(settings.tilesPerRow)

/**
 * The grid of the Photos tab, with Years and Months, for one page. Its pictures live as long as the page. [onLevel] keeps a
 * density settled on here for the next start, as the Photos tab keeps its own.
 */
class TimelineGrid(private val images: Images, private val settings: StateFlow<PhotoGridSettings>, private val onLevel: (Int) -> Unit = {}) : PhotoGrid {
  override fun level(): Int = openingLevel(settings.value)

  @Composable
  override fun Photos(page: GridPage, header: @Composable () -> Unit) {
    val grid by settings.collectAsStateWithLifecycle()
    val source = page.source
    val pictures = remember(source) {
      val cards = minOf(OverviewTiles.BUDGET, images.budgets.tiles * 3 / 8)
      Triple(
        GridPictures(images) { source.details(it) },
        OverviewTiles(cards) { images.covers({ source.details(it) }, it) },
        OverviewTiles(cards) { images.covers({ source.details(it) }, it) },
      )
    }
    DisposableEffect(pictures) {
      onDispose {
        pictures.first.close()
        pictures.second.close()
        pictures.third.close()
      }
    }
    val timeline = rememberTimelineState()
    val strings = LocalStrings.current
    val facts = rememberFactsLoader(source, strings, marks = source::marks, count = AppGridWords(strings)::count) { timeline.redraw() }
    val index = rememberOverviewIndex(page.snapshot)
    val current by rememberUpdatedState(page)
    val listener = remember(timeline) {
      object : GridListener {
        override fun onOpen(position: Int) {
          val shown = current.snapshot
          if (position < shown.size) current.onOpen(shown.key(position))
        }

        override fun onLevel(level: Int) = this@TimelineGrid.onLevel(level)
      }
    }
    val selection = page.selection
    val onGrid = remember(selection) { selection?.let(::SelectionOnGrid) }
    val version = selection?.state?.collectAsStateWithLifecycle()?.value?.version ?: 0L
    val systemTop = if (page.isBelowBar) 0.dp else WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val systemBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val room = GridRoom(systemTop, systemBottom, (page.top - systemTop).coerceAtLeast(0.dp), (page.bottom - systemBottom).coerceAtLeast(0.dp))
    // How far it has scrolled: what was above the photos ended at the top of the grid plus the lane, and ends at the edge now.
    var lane by remember { mutableIntStateOf(-1) }
    val told = page.scroll?.let { rememberTimeOnScreen(timeline, page.snapshot, grid.dayHeadings) }
    page.scroll?.let { scroll ->
      val start = with(LocalDensity.current) { page.top.toPx() }
      LaunchedEffect(scroll, timeline, start) {
        // Nothing is known before the lane is measured and the grid has said where it ends.
        snapshotFlow { if (lane < 0 || timeline.edge == 0f) 0f else (start + lane - timeline.edge).coerceAtLeast(0f) }.collect { scroll.y = it }
      }
      LaunchedEffect(scroll, told) { scroll.time = told?.let { if (it.under.isEmpty()) it.line else "${it.line} ${it.under}" } }
    }
    Box(Modifier.fillMaxSize()) {
      TimelineLayers(
        page.overview, index, pictures.second, pictures.third, source.scope, Modifier.fillMaxSize(),
        OverviewRoom(room.topInset, room.bottomInset, room.head, room.foot), allPhotos = timeline,
      ) { isCovered ->
        Timeline(
          timeline, page.snapshot, pictures.first, list = source.scope, modifier = Modifier.fillMaxSize().testTag("grid"), room = room,
          options = TimelineOptions(
            level = openingLevel(grid),
            style = GridStyle(dayHeadings = grid.dayHeadings),
            rules = MarkRules.of(source.scope, grid.storageIndicator, grid.spaceBadges),
            smoothScrubbing = grid.smoothScrubbing,
            isSelectable = selection != null,
          ),
          facts = facts,
          selection = onGrid ?: GridSelection.None,
          selectionVersion = version,
          listener = listener,
          hold = isCovered,
          lane = if (page.scroll == null) header else ({ Box(Modifier.onSizeChanged { lane = it.height }) { header() } }),
        )
      }
    }
  }
}
