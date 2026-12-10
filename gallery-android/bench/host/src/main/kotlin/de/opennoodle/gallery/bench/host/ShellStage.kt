package de.opennoodle.gallery.bench.host

import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowInsetsCompat
import de.opennoodle.gallery.bench.probe.Point
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.shell.AccountMark
import de.opennoodle.gallery.feature.shell.Connection
import de.opennoodle.gallery.feature.shell.Shell
import de.opennoodle.gallery.feature.shell.ShellActions
import de.opennoodle.gallery.feature.shell.ShellContent
import de.opennoodle.gallery.feature.shell.ShellState
import de.opennoodle.gallery.feature.library.LibraryPage
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme

/** The shell over the pages that stand in for the tabs, and the real Library, in place of the grid while its scenes run. */
class ShellStage(private val activity: ComponentActivity, private val stage: FrameLayout, private val grid: View, private val library: LibraryBench) {
  /** A new one makes the Library anew, as at its first opening. */
  private var generation by mutableStateOf(0)

  private var view: ComposeView? = null
  val isTablet = activity.resources.configuration.smallestScreenWidthDp >= 600
  val tabs = if (isTablet) 4 else 3

  fun show() {
    grid.visibility = View.GONE
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent { Content() }
    }
  }

  fun hide() {
    view?.let(stage::removeView)
    view = null
    grid.visibility = View.VISIBLE
  }

  /** The Library's page is made anew when it is next shown; its lists are read again. */
  fun renewLibrary() {
    generation++
  }

  /** Where a tab's place is in the unfolded bar: the [index]th of its tabs as drawn, Search left out; worked out when none is drawn. */
  fun tab(index: Int): Point {
    taggedAll(stage) { it.startsWith("tab:") && it != "tab:Search" }.getOrNull(index)?.let { return it }
    val dp = activity.resources.displayMetrics.density
    val bar = minOf(stage.width - 40 * dp, (if (isTablet) 480 else 560) * dp)
    val below = WindowInsetsCompat.toWindowInsetsCompat(stage.rootWindowInsets).getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
    return Point((stage.width - bar) / 2 + bar / tabs * (index + .5f), stage.height - maxOf(26 * dp, below.toFloat()) - 32 * dp)
  }

  /** The Library page's tab, wherever the bar puts it. */
  fun library(): Point = tagged(stage, "tab:${Tab.Library.name}") ?: tab(tabs - 1)

  @Composable
  private fun Content() {
    var navigation by remember { mutableStateOf(Navigation()) }
    val actions = remember {
      object : ShellActions {
        override fun navigate(change: (Navigation) -> Navigation) {
          navigation = change(navigation)
        }
        override fun openAccount() = Unit
        override fun toggleReadOnly() = Unit
      }
    }
    val content = remember {
      val pages = Tab.entries.map { tab ->
        if (tab != Tab.Library) skeletonPage(tab) else TabPage(tab) { host -> key(generation) { LibraryPage(host, library.model, library.pictures, library.slots) } }
      }
      ShellContent(pages, null) { _, _ -> }
    }
    ProvideStrings(rememberStringsLoader()) {
      GalleryTheme {
        Shell(
          ShellState(navigation, Capabilities(setOf(Capability.SharedSpaces), loaded = true), Policy(), true, Connection.Fine, false, AccountMark("A", "pink", null, null, false)),
          content, actions,
        )
      }
    }
  }
}
