package de.opennoodle.gallery.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.collections.GridPage
import de.opennoodle.gallery.feature.collections.PageScroll
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.people.PersonGrid
import de.opennoodle.gallery.feature.people.PersonGridPhotos
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * A person's photos in the timeline's grid, as an album's are, with Years and Months of their own in the dock: a tap opens the
 * viewer among them ([open]). Nothing is selected on the page yet.
 */
internal class PersonTimelineGrid(private val grid: PhotoGrid, private val open: (TimelineScope, RowKey) -> Unit) : PersonGrid {
  @Composable
  override fun Photos(photos: PersonGridPhotos, header: @Composable () -> Unit, bottom: Dp, onHeader: (isGone: Boolean) -> Unit, modifier: Modifier) {
    val source = photos.source ?: return
    val scope = photos.scope ?: source.scope
    val overview = rememberOverviewState()
    val dock = LocalPageDock.current
    DisposableEffect(dock, overview) {
      dock?.grouping = overview
      onDispose { dock?.grouping = null }
    }
    val scroll = remember(photos.list) { PageScroll() }
    var height by remember { mutableIntStateOf(0) }
    val told by rememberUpdatedState(onHeader)
    // The header has gone once the photos have scrolled by all of it, and in Years and Months, which have none.
    LaunchedEffect(scroll, overview) { snapshotFlow { overview.current != Grouping.All || (height > 0 && scroll.y >= height) }.distinctUntilChanged().collect { told(it) } }
    Box(modifier) {
      grid.Photos(
        GridPage(source, photos.snapshot, null, overview, onOpen = { row -> open(scope, row) }, top = 0.dp, bottom = bottom, scroll = scroll),
      ) { Box(Modifier.onSizeChanged { height = it.height }) { header() } }
    }
  }
}
