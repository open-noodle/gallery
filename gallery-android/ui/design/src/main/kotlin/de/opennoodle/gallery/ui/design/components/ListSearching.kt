package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.shell.GroupingControl
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot
import de.opennoodle.gallery.ui.design.shell.PageDock
import kotlinx.coroutines.flow.first

// A list while its search is open (iOS `listSearching`): its last rows clear the field at the bottom, and
// when the search ends the list stands where it stood when the search began, whatever the filtering did to it meanwhile.

/** Below a list searched: the field's room, above the keyboard while it is up (iOS `Approved.Search.listRoom`). */
@Composable
fun listSearchRoom(isOn: Boolean): Dp = if (isOn) LIST_ROOM + WindowInsets.ime.asPaddingValues().calculateBottomPadding() else 0.dp

/** The dock under a page that stands over it for as long as the page is there, whatever it shows; null: there is none. */
@Composable
fun pageDock(): PageDock? {
  val dock = LocalPageDock.current
  DisposableEffect(dock) {
    dock?.wanted = true
    onDispose { dock?.wanted = false }
  }
  return dock?.takeIf { it.isShown }
}

/**
 * For a page that is a list with a search of its own: it stands over the dock, whose Search is the only way to that search on a phone
 * (iOS keeps its tab bar over every page). Called once, for as long as the page is there, whatever it shows. What the dock takes at the
 * bottom, or the field while [isSearched], above what the system's bar and the keyboard take.
 */
@Composable
fun dockedListRoom(isSearched: Boolean): Dp {
  val dock = pageDock()
  val system = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
  return when {
    isSearched -> LIST_ROOM
    dock != null -> (dock.room - system).coerceAtLeast(0.dp)
    else -> 0.dp
  }
}

/**
 * The same of a page of photos, with its Years, Months and All in the dock ([grouping], null while it has none). It leaves for a bar
 * of the page's own while [selecting]. What it covers at the bottom, the system's bar included; null: no dock here, and the page
 * draws the row itself. [isWanted] false: the page has no dock. As the first page of a tab it stands over the shell's dock always.
 */
@Composable
fun dockedPhotosRoom(grouping: GroupingControl?, isWanted: Boolean = true, selecting: Boolean = false): Dp? {
  val root = LocalTabRoot.current
  val dock = LocalPageDock.current?.takeIf { isWanted && root == null }
  DisposableEffect(dock, root) {
    dock?.wanted = true
    onDispose {
      dock?.wanted = false
      dock?.grouping = null
      dock?.selecting = false
      root?.grouping = null
    }
  }
  SideEffect {
    dock?.grouping = grouping
    dock?.selecting = selecting
    root?.grouping = grouping
  }
  return root?.room?.bottom ?: dock?.takeIf { it.isShown }?.room
}

/** For what stands in the middle of such a page, as "No results" does: in the middle of what [room] and the keyboard leave of it. */
@Composable
fun Modifier.aboveDock(room: Dp): Modifier =
  if (room > 0.dp) padding(bottom = room + WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()) else this

/** [grid] is back where it stood when [isOn] began, once it ends and the whole list is there again. */
@Composable
fun KeepsPlaceWhileSearched(isOn: Boolean, grid: LazyGridState) {
  // Index and offset; kept when the window turns and when the page is covered and drawn again.
  var kept by rememberSaveable { mutableStateOf<List<Int>?>(null) }
  LaunchedEffect(isOn) {
    if (isOn) {
      if (kept == null) kept = listOf(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
      return@LaunchedEffect
    }
    val (index, offset) = kept ?: return@LaunchedEffect
    kept = null
    // Until the list is laid out again it is no longer than what matched.
    snapshotFlow { grid.layoutInfo.totalItemsCount }.first { it > index }
    grid.scrollToItem(index, offset)
  }
}

/** The field's own height with its margins. */
private val LIST_ROOM = 72.dp
