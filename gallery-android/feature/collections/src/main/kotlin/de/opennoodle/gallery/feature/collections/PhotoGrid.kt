package de.opennoodle.gallery.feature.collections

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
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
import de.opennoodle.gallery.ui.timeline.FactsLoader
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.GridSelection
import de.opennoodle.gallery.ui.timeline.GridStyle
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.MarkRules
import de.opennoodle.gallery.ui.timeline.SelectionOnGrid
import de.opennoodle.gallery.ui.timeline.Timeline
import de.opennoodle.gallery.ui.timeline.TimelineOptions
import de.opennoodle.gallery.ui.timeline.overview.OverviewRoom
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewIndex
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
)

/** Draws [GridPage]: the timeline's grid in the app, something plainer in tests. [header] scrolls with the photos, above them. */
@Stable
fun interface PhotoGrid {
  @Composable
  fun Photos(page: GridPage, header: @Composable () -> Unit)
}

/** The grid of the Photos tab, with Years and Months, for one page. Its pictures live as long as the page. */
class TimelineGrid(private val images: Images, private val settings: StateFlow<PhotoGridSettings>) : PhotoGrid {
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
    val scope = rememberCoroutineScope()
    val facts = remember(source, strings, scope) {
      FactsLoader(scope, source::marks, AppGridWords(strings)::count) { timeline.redraw() }.also { it.start() }
    }
    val index = rememberOverviewIndex(page.snapshot)
    val current by rememberUpdatedState(page)
    val listener = remember(timeline) {
      object : GridListener {
        override fun onOpen(position: Int) {
          val shown = current.snapshot
          if (position < shown.size) current.onOpen(shown.key(position))
        }
      }
    }
    val selection = page.selection
    val onGrid = remember(selection) { selection?.let(::SelectionOnGrid) }
    val version = selection?.state?.collectAsStateWithLifecycle()?.value?.version ?: 0L
    val systemTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val systemBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val room = GridRoom(systemTop, systemBottom, (page.top - systemTop).coerceAtLeast(0.dp), (page.bottom - systemBottom).coerceAtLeast(0.dp))
    Box(Modifier.fillMaxSize()) {
      TimelineLayers(
        page.overview, index, pictures.second, pictures.third, source.scope, Modifier.fillMaxSize(),
        OverviewRoom(room.topInset, room.bottomInset, room.head, room.foot), allPhotos = timeline,
      ) { isCovered ->
        Timeline(
          timeline, page.snapshot, pictures.first, list = source.scope, modifier = Modifier.fillMaxSize().testTag("grid"), room = room,
          options = TimelineOptions(
            level = Levels.of(grid.tilesPerRow),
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
          lane = header,
        )
      }
    }
  }
}
