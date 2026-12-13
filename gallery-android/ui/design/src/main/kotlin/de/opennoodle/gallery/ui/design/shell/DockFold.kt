package de.opennoodle.gallery.ui.design.shell

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll

/**
 * Whether the dock is folded into one row (`2026-11-17-mobile-nav-dock-design.md`): scrolling down folds it, scrolling up or
 * being near the top unfolds it. A page reports its scrolling, with [foldsDock] or, for a view of its own, directly.
 */
@Stable
class DockFold(private val density: Float) {
  var folded by mutableStateOf(false)
    private set

  /** While set, a page's top does not unfold it: one composed ahead and unseen says where its top is, which is not the shown page's. */
  var isHeld = false

  /** Travel in the present direction. A jittery finger does not flap the dock. */
  private var run = 0f

  /**
   * The content moved by [by] pixels, positive towards its end, and is now [offset] pixels from its top. [atEnd]: the last of
   * it is on screen, where what springs back is not the user asking for the dock.
   */
  fun scrolled(by: Float, offset: Float, atEnd: Boolean = false) {
    if (offset < NEAR_TOP * density) return unfold()
    if (atEnd || by == 0f) return
    run = if (run * by < 0) by else run + by
    if (run > TRAVEL * density) folded = true else if (run < -TRAVEL * density) folded = false
  }

  /** A page is at its top: unfolds, unless that page is composed ahead and unseen ([isHeld]). */
  fun atTop() {
    if (!isHeld) unfold()
  }

  /** Another tab, the circle was tapped, or the content is at its top without having scrolled there. */
  fun unfold() {
    run = 0f
    folded = false
  }

  companion object {
    const val TRAVEL = 24f
    const val NEAR_TOP = 30f

    /** This close to its end counts as being there. */
    const val END = 4f
  }
}

/** [offset] in pixels from the top, anything large once the top is far; [atEnd] when the last of it is on screen. */
@Composable
fun Modifier.foldsDock(fold: DockFold, offset: () -> Float, atEnd: () -> Boolean): Modifier {
  LaunchedEffect(fold) { snapshotFlow { offset() <= 0f }.collect { if (it) fold.atTop() } }
  val connection = remember(fold) {
    object : NestedScrollConnection {
      override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        when {
          consumed.y != 0f -> fold.scrolled(-consumed.y, offset(), atEnd())
          // Pulled down at the top, which moves nothing.
          available.y > 0f -> fold.unfold()
        }
        return Offset.Zero
      }
    }
  }
  return nestedScroll(connection)
}

@Composable
fun Modifier.foldsDock(fold: DockFold, scroll: ScrollState): Modifier =
  foldsDock(fold, { scroll.value.toFloat() }, { !scroll.canScrollForward })

@Composable
fun Modifier.foldsDock(fold: DockFold, list: LazyListState): Modifier =
  foldsDock(fold, { if (list.firstVisibleItemIndex > 0) FAR else list.firstVisibleItemScrollOffset.toFloat() }, { !list.canScrollForward })

@Composable
fun Modifier.foldsDock(fold: DockFold, grid: LazyGridState): Modifier =
  foldsDock(fold, { if (grid.firstVisibleItemIndex > 0) FAR else grid.firstVisibleItemScrollOffset.toFloat() }, { !grid.canScrollForward })

private const val FAR = 1e6f
