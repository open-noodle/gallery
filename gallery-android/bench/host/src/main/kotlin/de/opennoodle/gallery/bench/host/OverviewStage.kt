package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Process
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.opennoodle.gallery.bench.probe.DrawMeter
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.bench.probe.ScrubHandle
import de.opennoodle.gallery.bench.probe.ScrubPath
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.ServerSize
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.shell.AccountMark
import de.opennoodle.gallery.feature.shell.Connection
import de.opennoodle.gallery.feature.shell.Shell
import de.opennoodle.gallery.feature.shell.ShellActions
import de.opennoodle.gallery.feature.shell.ShellContent
import de.opennoodle.gallery.feature.shell.ShellState
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.timeline.overview.AllPhotos
import de.opennoodle.gallery.ui.timeline.overview.CardsFrameHook
import de.opennoodle.gallery.ui.timeline.overview.OverviewFlags
import de.opennoodle.gallery.ui.timeline.overview.OverviewListener
import de.opennoodle.gallery.ui.timeline.overview.OverviewRoom
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewIndex
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewTitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Years, Months and All in the shell, with its header and dock, in place of the grid while their scenes run: 200,000 photos, covers
 * by the app's own way from a server that answers at once.
 */
class OverviewStage(private val activity: ComponentActivity, private val stage: FrameLayout, private val grid: View, private val photos: Photos, private val days: IntArray, private val meter: DrawMeter) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val previews by lazy { Previews() }
  private val images = Images(
    activity, scope, Settings,
    { location -> if (location.size == ServerSize.Preview) previews.jpeg(id(location.path[1])) else photos.jpeg(id(location.path[1]).toInt()) },
    MutableStateFlow(ServerLink("https://photos.example.org", ServerState.Reachable)),
  )
  private val years = OverviewTiles { images.covers(::details, it) }
  private val months = OverviewTiles { images.covers(::details, it) }
  private val state = OverviewState()
  private var snapshot by mutableStateOf(snapshot(1))
  private var view: ComposeView? = null
  private val flags = OverviewFlags(
    pinchInForMore = !activity.intent.getBooleanExtra("pinchApart", false), backSteps = activity.intent.getBooleanExtra("backSteps", false),
    yearColumns = activity.intent.getIntExtra("yearColumns", 3), daysPanel = !activity.intent.getBooleanExtra("noDays", false),
  )
  private val rtl = activity.intent.getBooleanExtra("rtl", false)

  private fun id(path: String) = RemoteId.parse(path)!!.low

  private fun snapshot(version: Long): IndexSnapshot = IndexSnapshot(
    version, days.size, null, LongArray(days.size) { days.size - it.toLong() }, days, IntArray(days.size) { photos.color(it) }, IntArray(days.size) { 32 },
    days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray(),
  )

  private fun details(rows: List<RowKey>): List<AssetDetails> = rows.map { row ->
    AssetDetails(
      AssetRef(row, RemoteId(1, row.low)), RemoteId(0, 1), AssetKind.Image, "", 0, 0, 4000, 3000, null, isFavorite = false, isEdited = false, motionVideo = null,
      isMotion = false, isAnimated = false, visibility = AssetVisibility.Timeline, deletedAt = null, uploadedAt = null, stack = null, library = null,
      thumbHash = null, deviceVersion = null, orientation = 0,
    )
  }

  fun show() {
    grid.visibility = View.GONE
    // Every run starts with nothing decoded; the previews are made before anything is measured.
    previews.jpeg(0)
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent { Content() }
    }
  }

  private fun hide() {
    view?.let(stage::removeView)
    view = null
    grid.visibility = View.VISIBLE
  }

  private val handle = object : ScrubHandle {
    private val dp = activity.resources.displayMetrics.density
    override val x get() = stage.width - 12 * dp
    override val y get() = state.cards!!.scrubber.handleY
    override val top get() = state.cards!!.scrubber.area.top
    override val bottom get() = state.cards!!.scrubber.area.bottom
  }

  fun scenes(to: ScenesBuilder) = with(to) {
    step {
      show()
      pause(2500)
      state.choose(Grouping.Years)
      pause(2500)
    }
    scene("fling years", Kind.OVERVIEW) { flings(5) }
    scene("scrub years", Kind.OVERVIEW) { scrub(handle, 4000, ScrubPath.sweep) }
    scene("pinch years", Kind.OVERVIEW) {
      repeat(3) {
        pinch(screen.height * .4f, screen.height * .22f, 400)
        pinch(screen.height * .22f, screen.height * .4f, 400)
      }
    }
    // Into the end of the list, and what it gives there.
    scene("years end", Kind.OVERVIEW) {
      scrub(handle, 1500) { it }
      flings(3)
    }
    step {
      state.choose(Grouping.Months)
      pause(1000)
      state.scrollToTop()
      pause(2000)
    }
    scene("fling months", Kind.OVERVIEW) { flings(5) }
    scene("scrub months", Kind.OVERVIEW) { scrub(handle, 4000, ScrubPath.sweep) }
    scene("pinch months", Kind.OVERVIEW) {
      repeat(3) {
        pinch(screen.height * .4f, screen.height * .22f, 400)
        pinch(screen.height * .22f, screen.height * .4f, 400)
      }
    }
    scene("switching", Kind.OVERVIEW) {
      repeat(3) {
        for (to in listOf(Grouping.All, Grouping.Months, Grouping.Years, Grouping.Months)) {
          state.choose(to)
          pause(700)
        }
      }
    }
    step { load.start() }
    scene("fling months, syncing", Kind.OVERVIEW) { flings(5) }
    step {
      load.stop()
      state.choose(Grouping.All)
      pause(1000)
      hide()
    }
  }

  /** What a sync does to these: another list four times a second, read and told apart in the background. */
  private val load = object {
    @Volatile private var isOn = false
    private var thread: Thread? = null

    fun start() {
      isOn = true
      thread = thread(name = "sync") {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var version = 1L
        while (isOn) {
          val next = snapshot(++version)
          stage.post { snapshot = next }
          Thread.sleep(250)
        }
      }
    }

    fun stop() {
      isOn = false
      thread?.join()
    }
  }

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
    val content = remember { ShellContent(Tab.entries.map { tab -> if (tab == Tab.Photos) TabPage(tab) { Page(it) } else skeletonPage(tab) }, null) { _, _ -> } }
    ProvideStrings(rememberStringsLoader()) {
      GalleryTheme {
        CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
          Shell(
            ShellState(navigation, Capabilities(setOf(Capability.SharedSpaces), loaded = true), Policy(), true, Connection.Fine, false, AccountMark("A", "pink", null, null, false)),
            content, actions,
          )
        }
      }
    }
  }

  @Composable
  private fun Page(host: TabHost) {
    val index = rememberOverviewIndex(snapshot)
    val title = rememberOverviewTitle(state, index)
    SideEffect {
      host.grouping = state
      host.title = title
    }
    OnBack(BackLayer.Page, flags.backSteps && host.isShown && state.current != Grouping.All) { state.stepBack() }
    LaunchedEffect(host) { host.taps.collect { if (it.again) state.scrollToTop() } }
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listener = remember(host) {
      object : OverviewListener {
        override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = host.dock.scrolled(by, offset, atEnd)
      }
    }
    val all = remember { At() }
    TimelineLayers(
      state, index, years, months, "all", Modifier.fillMaxSize(),
      OverviewRoom(top, bottom, (host.room.top - top).coerceAtLeast(0.dp), (host.room.bottom - bottom).coerceAtLeast(0.dp)),
      flags, listener, host.isShown, CardsFrameHook { meter.draw(it) }, all,
    ) { AndroidView({ GridView(it, photos, days, Slow.None) }, Modifier.fillMaxSize()) }
  }

  /** The sample's grid cannot be put anywhere; slice 13b's can. */
  private inner class At : AllPhotos {
    private var row: RowKey? = null
    private var day = 0
    override fun position(): TimelineAnchor = row?.let { TimelineAnchor(it, day, 0) } ?: TimelineAnchor(snapshot.key(0), snapshot.days[0], 0)
    override fun show(row: RowKey, day: Int) {
      this.row = row
      this.day = day
    }
  }

  private object Settings : ImageSettings {
    override val preferRemote = MutableStateFlow(false)
    override val thumbnailBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override val previewBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override suspend fun setPreferRemote(value: Boolean) = Unit
    override suspend fun setCacheBytes(thumbnails: Long, previews: Long) = Unit
  }

  /** Generated JPEGs of the size of the server's previews. */
  private class Previews {
    private val jpegs = Array(KINDS) { k ->
      val random = Random(k)
      val b = Bitmap.createBitmap(1440, 1080, Bitmap.Config.ARGB_8888)
      val c = Canvas(b)
      fun color() = Color.HSVToColor(floatArrayOf(random.nextFloat() * 360, .2f + random.nextFloat() * .6f, .3f + random.nextFloat() * .7f))
      c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 1440f, 1080f, color(), color(), Shader.TileMode.CLAMP) })
      val p = Paint(Paint.ANTI_ALIAS_FLAG)
      repeat(400) {
        p.color = color()
        p.alpha = 90
        c.drawCircle(random.nextFloat() * 1440, random.nextFloat() * 1080, 4 + random.nextFloat() * random.nextFloat() * 180, p)
      }
      ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
    }

    fun jpeg(id: Long) = jpegs[Math.floorMod(id * 7919L, KINDS.toLong()).toInt()]

    private companion object {
      const val KINDS = 24
    }
  }
}
