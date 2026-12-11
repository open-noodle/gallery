package de.opennoodle.gallery.ui.design.shell

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * The page of a tab, as its slice registers it with the app. The shell shows it and knows nothing of it. It stays composed
 * while another tab is shown; [TabHost.isShown] says which.
 */
class TabPage(val tab: Tab, val content: @Composable (TabHost) -> Unit)

/** What the shell covers of a page: [top] by the header, [bottom] by the unfolded dock. Folding changes neither. */
data class ShellRoom(val top: Dp = 0.dp, val bottom: Dp = 0.dp)

/** [again]: the tab was already shown. Its page scrolls to the top then, and either way asks its server lists again. */
data class TabTap(val again: Boolean)

/**
 * A header's text. [order] grows with what it counts, such as time, and says which way a change rolls; texts of another
 * [kind] fade.
 */
data class TabTitle(val text: String, val line: String? = null, val order: Long = 0, val kind: Int = 0)

/** What the shell and the page of a tab tell each other. One per tab and session. */
@Stable
class TabHost(val tab: Tab, val dock: DockFold, private val onOpen: (Route) -> Unit = {}) {
  // From the shell.
  var room by mutableStateOf(ShellRoom())
  var isShown by mutableStateOf(false)
  var policy by mutableStateOf(Policy.Denied)

  /** The tabs of the bar now, in its order. */
  var tabs by mutableStateOf(listOf(Tab.Photos, Tab.Spaces, Tab.Library))

  private val tapped = MutableSharedFlow<TabTap>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** Taps on this tab's place in the bar. Not repeated for a page that comes later: it asks by itself when it starts. */
  val taps: Flow<TabTap> = tapped.asSharedFlow()

  fun tap(tap: TabTap) {
    tapped.tryEmit(tap)
  }

  // From the page.

  /** Null: the tab's own name, beside the Gallery mark. */
  var title by mutableStateOf<TabTitle?>(null)

  /** The mark and the tab's name stand for [title] for now: the Library at the very top of All. Changes swirl. */
  var markStands by mutableStateOf(false)

  /** Photos lie under the header, darkened: it is white, has no band of its own, and so are the status bar's icons. */
  var overPhotos by mutableStateOf(false)

  /** Between the title and the account. */
  var actions by mutableStateOf<(@Composable RowScope.() -> Unit)?>(null)

  /** Null: no Years, Months, All. */
  var grouping by mutableStateOf<GroupingControl?>(null)

  /** Null: no such button. Only beside [grouping]. */
  var display by mutableStateOf<DisplayOptions?>(null)

  /** Hides the dock. The page's own bar takes its place. */
  var selecting by mutableStateOf(false)

  fun open(route: Route) = onOpen(route)
}

/**
 * Set where a page of the stack is the first page of a tab (spec 6: a place of the bar such as People): the shell's header is its
 * bar, with the mark and the tab's name and the page's actions, and the tab's room is its room. Null on a page of the stack.
 */
val LocalTabRoot = compositionLocalOf<TabHost?> { null }

/**
 * What stands in a page's title while it is searched (search spec O1): the search's count and its menu. Null: the page's own
 * title.
 */
val LocalTitleSlot = compositionLocalOf<(@Composable () -> Unit)?> { null }

/** What may be done here. Denied until somebody says otherwise. */
val LocalPolicy = compositionLocalOf { Policy.Denied }
