package de.opennoodle.gallery.bench.host

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.BitmapFactory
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
    thread(name = "photos") {
      val photos = Photos()
      val core = FakeCore(photos, CELLS)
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
    val opened = OpenPhoto(this, view) { row -> photos.jpeg(row.low).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
    view.listener = object : GridListener {
      override fun onOpen(position: Int) {
        view.model.snapshot?.let { opened.open(it.key(position)) }
      }
    }
    onBackPressedDispatcher.addCallback(this, opened.back)
    val grid = FrameLayout(this).apply {
      addView(view)
      addView(opened)
    }
    val stage = FrameLayout(this).apply {
      setBackgroundColor(Color.WHITE)
      addView(grid)
    }
    setContentView(stage)
    val dp = resources.displayMetrics.density
    ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.setRoom(bars.top.toFloat(), bars.bottom.toFloat(), 84 * dp, 120 * dp)
      insets
    }
    val overview = OverviewStage(this, stage, grid, core, images, made, meter)
    if (intent.getBooleanExtra("overview", false)) return overview.show()
    view.submit(core.first, wave = true)
    val load = Load(core) { snapshot -> view.post { view.submit(snapshot) } }
    if (intent.getBooleanExtra("bench", false)) {
      Bench.start(this, stage, GridScenes(view, core, selection, images, load, ShellStage(this, stage, grid, LibraryBench(core, images, scope)), overview, MemoriesStage(this, stage, grid), slow), meter)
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
  private val shell: ShellStage, private val overview: OverviewStage, private val memories: MemoriesStage, slow: Slow,
) : SceneProvider {
  override val facts = mapOf("cells" to "200000", "variant" to slow.name.lowercase())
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
    // Library made anew and opened: its lists read, its covers loaded and faded in.
    scene("library open", Kind.TRANSITION) {
      repeat(3) {
        tap(shell.tab(0))
        pause(400)
        shell.renewLibrary()
        pause(300)
        tap(shell.tab(shell.tabs - 1))
        pause(1500)
      }
    }
    scene("library scroll", Kind.TRANSITION) {
      repeat(3) {
        drag(screen.at(.5f, .8f), screen.at(.5f, .25f), 300)
        pause(500)
        drag(screen.at(.5f, .25f), screen.at(.5f, .8f), 300)
        pause(500)
      }
    }
    step { shell.hide() }
    overview.scenes(this)
    memories.scenes(this)
  }
}
