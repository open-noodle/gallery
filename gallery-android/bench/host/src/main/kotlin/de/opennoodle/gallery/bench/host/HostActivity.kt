package de.opennoodle.gallery.bench.host

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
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
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.ServerSize
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.timeline.FrameHook
import de.opennoodle.gallery.ui.timeline.FrameHooks
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.TimelineView
import de.opennoodle.gallery.ui.timeline.overview.CardsFrameHook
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
 * Without `bench` it is the app over the made-up library, to play with; `--ez rtl true` lays it out right to left. Every scene runs in
 * the app as it is signed in ([BenchApp]): the shell, its tabs, and what opens over them.
 */
class HostActivity : ComponentActivity() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var app: BenchApp? = null

  /** The harness as it runs, for its tests. */
  internal val bench: BenchApp? get() = app

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    setContentView(View(this))
    // --extra cells=600000 measures a bigger library than the usual one.
    val cells = intent.getStringExtra("cells")?.toIntOrNull()?.takeIf { it > 0 } ?: CELLS
    thread(name = "photos") {
      val photos = Photos()
      val core = FakeCore(photos, cells)
      // Made before anything is measured.
      BenchApp.PREVIEWS.jpeg(0)
      runOnUiThread { if (!isDestroyed) show(photos, core) }
    }
  }

  private fun show(photos: Photos, core: FakeCore) {
    val slow = Slow.entries.firstOrNull { it.name.equals(intent.getStringExtra("slow"), true) } ?: Slow.None
    // The app's own way to a picture, from a server that answers at once: the disk cache, the decoders, pages and tiles.
    val images = Images(
      this, scope, Settings,
      { location ->
        val key = location.path.getOrNull(1)?.let(RemoteId::parse)?.low ?: 0
        if (location.size == ServerSize.Preview) BenchApp.PREVIEWS.jpeg(key) else photos.jpeg(key)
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
    // What the grid and the cards of Years and Months draw is counted; the app's pages are unchanged.
    val hooks = FrameHooks(
      FrameHook { body ->
        meter.draw(body)
        if (slow == Slow.Busy) busy()
      },
      CardsFrameHook { meter.draw(it) },
    )
    val app = BenchApp(this, core, images, hooks, SearchStage.Server()).also { this.app = it }
    val stage = app.open()
    // --es sizes albums:large,people:small: the Collections page at those sizes (contact sheets of #1425).
    intent.getStringExtra("sizes")?.let(app::sized)
    setContentView(stage)
    val load = Load(core) { snapshot -> app.photosList.value = TimelineState.Ready(snapshot) }
    if (intent.getBooleanExtra("bench", false)) {
      Bench.start(
        this, stage,
        GridScenes(app, load, ShellScenes(app), OverviewStage(app), MemoriesStage(app), SearchStage(this, app), EditorBench(app), slow),
        meter,
      )
    }
  }

  private var spins = 0L

  private fun busy() {
    val until = System.nanoTime() + 12_000_000
    while (System.nanoTime() < until) spins++
  }

  override fun onDestroy() {
    app?.close()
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

/**
 * The Photos tab's grid: its scenes, then those that run while a sync and the hasher do, then the shell's, then those of Years and
 * Months, the memories, the search and the editor.
 */
private class GridScenes(
  private val app: BenchApp, private val load: Load, private val shell: ShellScenes, private val overview: OverviewStage, private val memories: MemoriesStage,
  private val search: SearchStage, private val editor: EditorBench, slow: Slow,
) : SceneProvider {
  private val core = app.core
  override val facts = mapOf("cells" to "${core.size}", "variant" to slow.name.lowercase())
  override val countsDrawing = true

  /** The Photos tab's grid, as it is drawn now. */
  private val view: TimelineView get() = app.grid()!!

  override fun state() = "z${app.grid()?.model?.settled}"

  private val handle = object : ScrubHandle {
    override val x get() = view.width - 12 * view.resources.displayMetrics.density
    override val y get() = view.handleY
    override val top get() = view.scrubTop
    override val bottom get() = view.scrubBottom
  }

  override suspend fun ready() {
    while ((app.grid()?.height ?: 0) == 0) delay(50)
    // Every run starts with nothing on the disk; the second pass has what the first one left there.
    app.images.clear()
    delay(3000)
  }

  private val isOpen get() = app.viewer.opened != null

  override fun scenes() = buildScenes {
    step {
      app.reset()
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
    // The viewer, each scene from the grid and back to it.
    scene("viewer open", Kind.VIEWER) {
      repeat(3) {
        tap(screen.at(.3f, .4f))
        await(2000) { isOpen }
        pause(700)
        back(commit = true, ms = 250)
        await(2000) { !isOpen }
        pause(500)
      }
    }
    step {
      tap(screen.at(.5f, .5f))
      await(2000) { isOpen }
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
    // The photo in depth, swaying on its own and steered by a held finger, then the photo again.
    step {
      app.viewer.close()
      pause(500)
      tap(screen.at(.5f, .5f))
      await(2000) { isOpen }
      pause(900)
    }
    scene("viewer spatial", Kind.VIEWER) {
      tap(app.viewerButton("viewer-spatial"))
      pause(4500)
      longPressDrag(screen.at(.3f, .55f), screen.at(.7f, .4f), 1400)
      pause(1500)
      tap(app.viewerButton("viewer-spatial"))
      pause(700)
    }
    scene("viewer close", Kind.VIEWER) {
      drag(screen.at(.5f, .45f), screen.at(.5f, .8f), 180)
      await(2000) { !isOpen }
      pause(500)
      repeat(2) {
        tap(screen.at(.7f, .55f))
        await(2000) { isOpen }
        pause(700)
        // Away from the photo, which the close flies back to.
        drag(screen.at(.8f, .5f), screen.at(.2f, .5f), 140)
        pause(500)
        drag(screen.at(.5f, .45f), screen.at(.5f, .85f), 160)
        await(2000) { !isOpen }
        pause(500)
      }
    }
    // Whatever the gestures left, the grid is alone again for what follows.
    step {
      app.viewer.close()
      pause(500)
    }
    // The app's selection: the selection's bar takes the dock's place while it holds photos.
    scene("drag select", Kind.GRID) {
      repeat(2) {
        longPressDrag(screen.at(.2f, .35f), screen.at(.7f, .75f), 900)
        pause(200)
        app.photos.selection.value?.clear()
      }
    }
    // What a deletion elsewhere does: the next list, through the tab's model, as the database hands it on.
    scene("remove 24", Kind.GRID) {
      repeat(3) {
        app.photosList.value = TimelineState.Ready(core.without(view.model.topPosition() + 2, 24))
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
      app.photos.change { it.copy(density = null) }
      view.snapTo(Levels.of(app.photos.grid.value.tilesPerRow))
      load.start()
      pause(1500)
    }
    scene("fling days, syncing", Kind.GRID) { flings(5) }
    scene("pinch out, syncing", Kind.GRID) { repeat(3) { pinch(screen.height * .5f, screen.height * .18f, 450) } }
    scene("fling dense, syncing", Kind.GRID) { flings(6) }
    scene("scrub, syncing", Kind.GRID) { scrub(handle, 5000, ScrubPath.sweep) }
    step {
      load.stop()
      app.reset()
      pause(1000)
    }
    // The tab made anew, as when the app starts: its list loading, then there, and the wave it comes in with.
    scene("first wave", Kind.GRID) {
      repeat(2) {
        app.photosList.value = TimelineState.Loading
        app.photosGeneration++
        pause(300)
        app.photosList.value = TimelineState.Ready(core.first)
        pause(1200)
      }
    }
    step {
      app.reset()
      pause(1000)
    }
    shell.scenes(this)
    overview.scenes(this)
    memories.scenes(this)
    search.scenes(this)
    editor.scenes(this)
  }
}
