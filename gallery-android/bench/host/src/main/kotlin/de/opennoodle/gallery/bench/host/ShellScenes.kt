package de.opennoodle.gallery.bench.host

import androidx.core.view.WindowInsetsCompat
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.Point
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.model.Tab

/**
 * The shell with the tabs of the bar the app starts with: Photos over the made-up library, Albums and Spaces with their cards, and
 * Library with its shelves and rows, each the app's page. Search stands beside them in the dock, as in the app.
 */
class ShellScenes(private val app: BenchApp) {
  private val stage get() = app.view
  private val isTablet = app.view.resources.configuration.smallestScreenWidthDp >= 600

  /** The tabs of the bar as drawn, Search left out, start to end. */
  private fun tabs(): List<Point> = taggedAll(stage) { it.startsWith("tab:") && it != "tab:Search" }

  /** Where the [index]th tab is drawn; worked out from the bar's width while none is (the dock folded away). */
  private fun tab(index: Int): Point {
    tabs().getOrNull(index)?.let { return it }
    val dp = stage.resources.displayMetrics.density
    val count = if (isTablet) 4 else 3
    val bar = minOf(stage.width - 40 * dp, (if (isTablet) 480 else 560) * dp)
    val below = WindowInsetsCompat.toWindowInsetsCompat(stage.rootWindowInsets).getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
    return Point((stage.width - bar) / 2 + bar / count * (index + .5f), stage.height - maxOf(26 * dp, below.toFloat()) - 32 * dp)
  }

  /** How many tabs the bar has, as it is drawn. */
  private fun count(): Int = tabs().size.takeIf { it > 0 } ?: if (isTablet) 4 else 3

  fun scenes(to: ScenesBuilder) = with(to) {
    // The shell composed the other tabs ahead long before (2 s after the start, then one each 0.4 s): not in the scenes.
    step { pause(1000) }
    scene("dock fold", Kind.TRANSITION) {
      repeat(5) {
        drag(screen.at(.5f, .6f), screen.at(.5f, .4f), 220)
        pause(700)
        drag(screen.at(.5f, .4f), screen.at(.5f, .6f), 220)
        pause(700)
      }
    }
    // Each is composed ahead and shown for the first time here, which is measured once on its own.
    scene("tab first", Kind.TRANSITION) {
      for (tab in 1 until count()) {
        tap(tab(tab))
        pause(700)
      }
    }
    scene("tab cycle", Kind.TRANSITION) {
      repeat(3) {
        for (tab in 0 until count()) {
          tap(tab(tab))
          pause(500)
        }
      }
    }
    // Library made anew while Photos is shown, as the shell composes it ahead, then opened: what a first visit costs now.
    step {
      tap(tab(0))
      pause(400)
      app.libraryGeneration++
      pause(2000)
    }
    scene("library open", Kind.TRANSITION) {
      tap(app.tab(Tab.Library) ?: tab(count() - 1))
      pause(1500)
    }
    // A tablet shows the whole page at once (2026-12-10): there is nothing to scroll, and a drag draws no frame.
    if (!isTablet) {
      scene("library scroll", Kind.TRANSITION) {
        repeat(3) {
          drag(screen.at(.5f, .8f), screen.at(.5f, .25f), 300)
          pause(500)
          drag(screen.at(.5f, .25f), screen.at(.5f, .8f), 300)
          pause(500)
        }
      }
    }
    // Back on Photos, at its top, for what follows.
    step {
      tap(app.tab(Tab.Photos) ?: tab(0))
      pause(600)
      app.reset()
      pause(1000)
    }
  }
}
