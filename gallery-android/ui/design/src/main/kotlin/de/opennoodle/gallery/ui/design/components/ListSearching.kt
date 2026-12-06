package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

// A list while its search is open (search spec 4.7, table 2; iOS `listSearching`): its last rows clear the field at the bottom, and
// when the search ends the list stands where it stood when the search began, whatever the filtering did to it meanwhile.

/** Below a list searched: the field's room, above the keyboard while it is up (iOS `Approved.Search.listRoom`). */
@Composable
fun listSearchRoom(isOn: Boolean): Dp = if (isOn) LIST_ROOM + WindowInsets.ime.asPaddingValues().calculateBottomPadding() else 0.dp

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

private val LIST_ROOM = 72.dp
