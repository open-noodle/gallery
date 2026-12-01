package de.opennoodle.gallery.bench.host

import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import de.opennoodle.gallery.bench.probe.Bench
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.SceneProvider
import de.opennoodle.gallery.bench.probe.ScrubPath
import de.opennoodle.gallery.bench.probe.buildScenes
import kotlinx.coroutines.delay
import kotlin.concurrent.thread

/**
 * `am start -n de.opennoodle.gallery.bench.host/.HostActivity --ez bench true --es run ID [--es only NAME] [--es slow busy]`.
 * Without `bench` it is a grid to play with; `--ez overview true` is Years, Months and All in the shell, with what D6 leaves open as
 * `--ez pinchApart|backSteps|noDays true --ei yearColumns 2`, and `--ez rtl true`.
 */
class HostActivity : ComponentActivity() {
  private var grid: GridView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    setContentView(View(this))
    val slow = intent.getStringExtra("slow").orEmpty()
    thread(name = "photos") {
      val photos = Photos()
      val days = sampleDays(CELLS)
      runOnUiThread { if (!isDestroyed) show(photos, days, Slow.entries.firstOrNull { it.name.equals(slow, true) } ?: Slow.None) }
    }
  }

  private fun show(photos: Photos, days: IntArray, slow: Slow) {
    val view = GridView(this, photos, days, slow)
    grid = view
    onBackPressedDispatcher.addCallback(this, view.back)
    val stage = FrameLayout(this)
    stage.addView(view)
    setContentView(stage)
    if (intent.getBooleanExtra("overview", false)) return OverviewStage(this, stage, view, photos, days, view.meter).show()
    if (intent.getBooleanExtra("bench", false)) Bench.start(this, stage, GridScenes(view, ShellStage(this, stage, view), OverviewStage(this, stage, view, photos, days, view.meter), MemoriesStage(this, stage, view), slow), view.meter)
  }

  override fun onDestroy() {
    grid?.close()
    super.onDestroy()
  }

  private companion object {
    const val CELLS = 200_000
  }
}

/** The prototype's grid scenes, plus selecting and opening; then the shell's, then those of Years and Months. */
private class GridScenes(private val view: GridView, private val shell: ShellStage, private val overview: OverviewStage, private val memories: MemoriesStage, slow: Slow) : SceneProvider {
  override val facts = mapOf("cells" to "200000", "variant" to slow.name.lowercase())
  override val countsDrawing = true

  override fun state() = "z${view.level}"

  override suspend fun ready() {
    while (view.height == 0) delay(50)
    delay(3000)
  }

  override fun scenes() = buildScenes {
    step {
      view.reset()
      pause(1500)
    }
    scene("fling days", Kind.GRID) { flings(5) }
    scene("scrub days", Kind.GRID) { scrub(view.handle, 4000, ScrubPath.sweep) }
    step { pause(1500) }
    scene("open and back", Kind.TRANSITION) {
      repeat(3) {
        tap(screen.at(.5f, .5f))
        pause(600)
        back(commit = false, ms = 350)
        pause(300)
        back(commit = true, ms = 250)
        pause(600)
      }
    }
    scene("drag select", Kind.GRID) {
      repeat(2) {
        longPressDrag(screen.at(.2f, .35f), screen.at(.7f, .75f), 900)
        pause(200)
        view.clearSelection()
      }
    }
    scene("pinch out", Kind.GRID) { repeat(3) { pinch(screen.height * .5f, screen.height * .18f, 450) } }
    scene("fling dense", Kind.GRID) { flings(6) }
    scene("dwell dense", Kind.GRID) { pause(2500) }
    scene("scrub sweep", Kind.GRID) { scrub(view.handle, 5000, ScrubPath.sweep) }
    scene("scrub shake", Kind.GRID) { scrub(view.handle, 5000, ScrubPath.shake) }
    scene("scrub steps", Kind.GRID) { scrub(view.handle, 6000, ScrubPath.steps) }
    wait("screen full", 8000) { view.filled }
    scene("dense drag", Kind.GRID) {
      repeat(3) {
        drag(screen.at(.4f, .8f), screen.at(.4f, .2f), 900)
        drag(screen.at(.4f, .2f), screen.at(.4f, .8f), 900)
      }
    }
    scene("pinch in", Kind.GRID) { repeat(3) { pinch(screen.height * .18f, screen.height * .5f, 450) } }
    step {
      shell.show()
      pause(2000)
    }
    scene("dock fold", Kind.TRANSITION) {
      repeat(5) {
        drag(screen.at(.5f, .6f), screen.at(.5f, .4f), 220)
        pause(700)
        drag(screen.at(.5f, .4f), screen.at(.5f, .6f), 220)
        pause(700)
      }
    }
    // Each is composed when it is first shown, which is measured once on its own.
    scene("tab first", Kind.TRANSITION) { for (tab in 1 until shell.tabs) { tap(shell.tab(tab)); pause(700) } }
    scene("tab cycle", Kind.TRANSITION) { repeat(3) { for (tab in 0 until shell.tabs) { tap(shell.tab(tab)); pause(500) } } }
    step { shell.hide() }
    overview.scenes(this)
    memories.scenes(this)
  }
}
