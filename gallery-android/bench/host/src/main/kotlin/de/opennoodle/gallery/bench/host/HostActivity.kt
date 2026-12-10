package de.opennoodle.gallery.bench.host

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import de.opennoodle.gallery.bench.probe.Bench
import de.opennoodle.gallery.bench.probe.DrawMeter
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.SceneProvider
import de.opennoodle.gallery.bench.probe.ScrubHandle
import de.opennoodle.gallery.bench.probe.ScrubPath
import de.opennoodle.gallery.bench.probe.buildScenes
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.ServerSize
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.timeline.AppGridWords
import de.opennoodle.gallery.ui.timeline.FrameHook
import de.opennoodle.gallery.ui.timeline.GridColors
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridStyle
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.RowSelection
import de.opennoodle.gallery.ui.timeline.TimelineView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.concurrent.thread

/** Ways to make the grid worse on purpose, to prove that the gate notices. */
enum class Slow { None, Busy }

/**
 * `am start -n de.opennoodle.gallery.bench.host/.HostActivity --ez bench true --es run ID [--es only NAME] [--es slow busy]`.
 * Without `bench` it is a grid to play with; `--ez headings true` gives its days headings. `--ez overview true` is Years, Months and All in
 * the shell, with what D6 leaves open as `--ez pinchApart|backSteps|noDays true --ei yearColumns 2`, and `--ez rtl true`.
 */
class HostActivity : ComponentActivity() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val previews by lazy { Previews() }
  private var pictures: GridPictures? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    setContentView(View(this))
    // --extra cells=600000 measures a bigger library than the usual one.
    val cells = intent.getStringExtra("cells")?.toIntOrNull()?.takeIf { it > 0 } ?: CELLS
    thread(name = "photos") {
      val photos = Photos()
      val core = FakeCore(photos, cells)
      runOnUiThread { if (!isDestroyed) show(photos, core) }
    }
  }

  private fun show(photos: Photos, core: FakeCore) {
    val slow = Slow.entries.firstOrNull { it.name.equals(intent.getStringExtra("slow"), true) } ?: Slow.None
    // The app's own way to a picture, from a server that answers at once: the disk cache, the decoders, pages and tiles.
    val images = Images(
      this, scope, Settings,
      { location ->
        val key = RemoteId.parse(location.path[1])!!.low
        if (location.size == ServerSize.Preview) previews.jpeg(key) else photos.jpeg(key)
      },
      MutableStateFlow(ServerLink("https://photos.example.org", ServerState.Reachable)),
    )
    registerComponentCallbacks(object : ComponentCallbacks2 {
      override fun onTrimMemory(level: Int) = images.onTrimMemory(level)
      override fun onConfigurationChanged(newConfig: Configuration) = Unit
      @Deprecated("What it stands for is part of onTrimMemory.")
      override fun onLowMemory() = Unit
    })
    val meter = DrawMeter()
    // Made before anything is measured.
    previews.jpeg(0)
    val selection = RowSelection()
    val made = GridPictures(images, core::details).also { pictures = it }
    val view = TimelineView(this).apply {
      words = AppGridWords(StringsLoader(applicationContext).load(resources.configuration))
      colors = GridColors(Color.BLACK, Color.WHITE, 0xFF4250AF.toInt(), Color.WHITE, 0xFFE6E6EA.toInt())
      this.selection = selection
      pictures = made
      // The heavier of the two ways.
      isSmoothScrubbing = true
      setStyle(GridStyle(dayHeadings = intent.getBooleanExtra("headings", false)))
      frameHook = FrameHook { body ->
        meter.draw(body)
        if (slow == Slow.Busy) busy()
      }
    }
    val grid = FrameLayout(this).apply { addView(view) }
    val stage = FrameLayout(this).apply {
      setBackgroundColor(Color.WHITE)
      addView(grid)
    }
    setContentView(stage)
    val viewer = ViewerHost(this, grid, view, core, images, scope)
    view.listener = object : GridListener {
      override fun onOpen(position: Int) {
        view.model.snapshot?.let { viewer.open(it.key(position)) }
      }

      override fun onPress(position: Int) {
        view.model.snapshot?.let { viewer.preload(it.key(position)) }
      }
    }
    val dp = resources.displayMetrics.density
    ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.setRoom(bars.top.toFloat(), bars.bottom.toFloat(), 84 * dp, 120 * dp)
      insets
    }
    val overview = OverviewStage(this, stage, grid, core, images, made, meter)
    if (intent.getBooleanExtra("overview", false)) return overview.show()
    view.submit(core.first, wave = true)
    val load = Load(core) { snapshot ->
      view.post {
        view.submit(snapshot)
        viewer.submit(snapshot)
      }
    }
    if (intent.getBooleanExtra("bench", false)) {
      Bench.start(this, stage, GridScenes(view, core, selection, images, load, ShellStage(this, stage, grid, LibraryBench(core, images, scope)), overview, MemoriesStage(this, stage, grid), SearchStage(this, stage, grid, core, images), EditorBench(this, stage, grid), viewer, slow), meter)
    }
  }

  private var spins = 0L

  private fun busy() {
    val until = System.nanoTime() + 12_000_000
    while (System.nanoTime() < until) spins++
  }

  override fun onDestroy() {
    pictures?.close()
    scope.cancel()
    super.onDestroy()
  }

  private object Settings : ImageSettings {
    override val preferRemote = MutableStateFlow(false)
    override val thumbnailBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override val previewBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override suspend fun setPreferRemote(value: Boolean) = Unit
    override suspend fun setCacheBytes(thumbnails: Long, previews: Long) = Unit
  }

  private companion object {
    const val CELLS = 200_000
  }
}

/** The grid's scenes, then those that run while a sync and the hasher do, then the shell's, then those of Years and Months. */
private class GridScenes(
  private val view: TimelineView, private val core: FakeCore, private val selection: RowSelection, private val images: Images, private val load: Load,
  private val shell: ShellStage, private val overview: OverviewStage, private val memories: MemoriesStage, private val search: SearchStage, private val editor: EditorBench,
  private val viewer: ViewerHost, slow: Slow,
) : SceneProvider {
  override val facts = mapOf("cells" to "${core.size}", "variant" to slow.name.lowercase())
  override val countsDrawing = true

  override fun state() = "z${view.model.settled}"

  private val handle = object : ScrubHandle {
    override val x get() = view.width - 12 * view.resources.displayMetrics.density
    override val y get() = view.handleY
    override val top get() = view.scrubTop
    override val bottom get() = view.scrubBottom
  }

  override suspend fun ready() {
    while (view.height == 0) delay(50)
    // Every run starts with nothing on the disk; the second pass has what the first one left there.
    images.clear()
    delay(3000)
  }

  private fun reset() {
    selection.clear()
    core.reset()
    view.snapTo(Levels.START)
    view.submit(core.first, afresh = true)
    viewer.submit(core.first)
  }

  override fun scenes() = buildScenes {
    step {
      reset()
      pause(1500)
    }
    scene("fling days", Kind.GRID) { flings(5) }
    scene("scrub days", Kind.GRID) { scrub(handle, 4000, ScrubPath.sweep) }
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
    // Slice 15: the viewer, each scene from the grid and back to it.
    scene("viewer open", Kind.VIEWER) {
      repeat(3) {
        tap(screen.at(.3f, .4f))
        await(2000) { viewer.isOpen }
        pause(700)
        back(commit = true, ms = 250)
        await(2000) { !viewer.isOpen }
        pause(500)
      }
    }
    step {
      tap(screen.at(.5f, .5f))
      await(2000) { viewer.isOpen }
      pause(900)
    }
    scene("viewer page", Kind.VIEWER) {
      repeat(4) {
        drag(screen.at(.8f, .5f), screen.at(.2f, .5f), 140)
        pause(450)
      }
      repeat(2) {
        drag(screen.at(.2f, .5f), screen.at(.8f, .5f), 140)
        pause(450)
      }
    }
    scene("viewer zoom", Kind.VIEWER) {
      repeat(2) {
        doubleTap(screen.at(.5f, .5f))
        pause(500)
        drag(screen.at(.7f, .6f), screen.at(.3f, .4f), 160)
        pause(500)
        doubleTap(screen.at(.5f, .5f))
        pause(500)
        pinch(screen.width * .2f, screen.width * .6f, 400)
        pause(500)
        pinch(screen.width * .6f, screen.width * .2f, 400)
        pause(600)
      }
    }
    // Slice 38: the photo in depth, swaying on its own and steered by a held finger, then the photo again.
    step {
      viewer.close()
      pause(500)
      tap(screen.at(.5f, .5f))
      await(2000) { viewer.isOpen }
      pause(900)
    }
    scene("viewer spatial", Kind.VIEWER) {
      tap(viewer.spatialButton())
      pause(4500)
      longPressDrag(screen.at(.3f, .55f), screen.at(.7f, .4f), 1400)
      pause(1500)
      tap(viewer.spatialButton())
      pause(700)
    }
    scene("viewer close", Kind.VIEWER) {
      drag(screen.at(.5f, .45f), screen.at(.5f, .8f), 180)
      await(2000) { !viewer.isOpen }
      pause(500)
      repeat(2) {
        tap(screen.at(.7f, .55f))
        await(2000) { viewer.isOpen }
        pause(700)
        // Away from the photo, which the close flies back to.
        drag(screen.at(.8f, .5f), screen.at(.2f, .5f), 140)
        pause(500)
        drag(screen.at(.5f, .45f), screen.at(.5f, .85f), 160)
        await(2000) { !viewer.isOpen }
        pause(500)
      }
    }
    // Whatever the gestures left, the grid is alone again for what follows.
    step {
      viewer.close()
      pause(500)
    }
    scene("drag select", Kind.GRID) {
      repeat(2) {
        longPressDrag(screen.at(.2f, .35f), screen.at(.7f, .75f), 900)
        pause(200)
        selection.clear()
        view.selectionMoved()
      }
    }
    scene("remove 24", Kind.GRID) {
      repeat(3) {
        view.submit(core.without(view.model.topPosition() + 2, 24))
        pause(900)
      }
    }
    scene("pinch out", Kind.GRID) { repeat(3) { pinch(screen.height * .5f, screen.height * .18f, 450) } }
    scene("fling dense", Kind.GRID) { flings(6) }
    scene("dwell dense", Kind.GRID) { pause(2500) }
    scene("scrub sweep", Kind.GRID) { scrub(handle, 5000, ScrubPath.sweep) }
    scene("scrub shake", Kind.GRID) { scrub(handle, 5000, ScrubPath.shake) }
    scene("scrub steps", Kind.GRID) { scrub(handle, 6000, ScrubPath.steps) }
    wait("screen full", 8000) { view.isComplete }
    scene("dense drag", Kind.GRID) {
      repeat(3) {
        drag(screen.at(.4f, .8f), screen.at(.4f, .2f), 900)
        drag(screen.at(.4f, .2f), screen.at(.4f, .8f), 900)
      }
    }
    scene("pinch in", Kind.GRID) { repeat(3) { pinch(screen.height * .18f, screen.height * .5f, 450) } }
    scene("pinch large", Kind.GRID) {
      repeat(2) {
        pinch(screen.height * .5f, screen.height * .25f, 450)
        pinch(screen.height * .25f, screen.height * .5f, 450)
      }
    }
    step {
      view.snapTo(Levels.START)
      load.start()
      pause(1500)
    }
    scene("fling days, syncing", Kind.GRID) { flings(5) }
    scene("pinch out, syncing", Kind.GRID) { repeat(3) { pinch(screen.height * .5f, screen.height * .18f, 450) } }
    scene("fling dense, syncing", Kind.GRID) { flings(6) }
    scene("scrub, syncing", Kind.GRID) { scrub(handle, 5000, ScrubPath.sweep) }
    step {
      load.stop()
      reset()
      pause(1000)
    }
    scene("first wave", Kind.GRID) {
      repeat(2) {
        view.submit(null)
        pause(300)
        view.submit(core.first, wave = true)
        pause(1200)
      }
    }
    step {
      shell.show()
      // The shell composes the other tabs ahead once the start has settled (2 s, then one each 0.4 s): not in the scenes.
      pause(4000)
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
    // Library made anew while Photos is shown, as the shell composes it ahead, then opened: what a first visit costs now.
    step {
      tap(shell.tab(0))
      pause(400)
      shell.renewLibrary()
      pause(2000)
    }
    scene("library open", Kind.TRANSITION) {
      tap(shell.library())
      pause(1500)
    }
    // A tablet shows the whole page at once (2026-12-10): there is nothing to scroll, and a drag draws no frame.
    if (!shell.isTablet) {
      scene("library scroll", Kind.TRANSITION) {
        repeat(3) {
          drag(screen.at(.5f, .8f), screen.at(.5f, .25f), 300)
          pause(500)
          drag(screen.at(.5f, .25f), screen.at(.5f, .8f), 300)
          pause(500)
        }
      }
    }
    step { shell.hide() }
    overview.scenes(this)
    memories.scenes(this)
    search.scenes(this)
    editor.scenes(this)
  }
}
