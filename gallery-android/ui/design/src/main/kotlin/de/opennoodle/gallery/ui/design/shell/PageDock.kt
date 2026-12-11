package de.opennoodle.gallery.ui.design.shell

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The dock over a page, as iOS keeps its tab bar under an album or a space: the tabs, and the page's Years, Months and All where
 * the Photos tab has them. One for each page of the stack; the shell shows the top page's.
 */
@Stable
class PageDock {
  // From the shell.

  /** Room the tabs take at the bottom, the system's bar included. Zero: no dock here (a phone lying down has its rail). */
  var tabs by mutableStateOf(0.dp)

  /** And the row of Years, Months and All above them. */
  var row by mutableStateOf(0.dp)

  // From the page.

  /** The page stands over the dock. */
  var wanted by mutableStateOf(false)

  /** Null: no Years, Months, All. */
  var grouping by mutableStateOf<GroupingControl?>(null)

  /** Hides the dock. The page's own bar takes its place. */
  var selecting by mutableStateOf(false)

  /** Where the page has room for it: the dock is shown. */
  val isShown: Boolean get() = wanted && tabs > 0.dp

  /** What the dock covers at the bottom of the page. */
  val room: Dp get() = if (tabs > 0.dp) tabs + if (grouping != null) row else 0.dp else 0.dp
}

/** The dock of the page being composed; null outside the shell's pages. */
val LocalPageDock = staticCompositionLocalOf<PageDock?> { null }
