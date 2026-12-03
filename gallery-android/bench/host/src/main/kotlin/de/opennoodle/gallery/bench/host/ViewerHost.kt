package de.opennoodle.gallery.bench.host

import android.view.View
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.ClipSources
import de.opennoodle.gallery.feature.viewer.ViewerAct
import de.opennoodle.gallery.feature.viewer.ViewerActions
import de.opennoodle.gallery.feature.viewer.ViewerOverlay
import de.opennoodle.gallery.feature.viewer.ViewerPicture
import de.opennoodle.gallery.feature.viewer.ViewerStage
import de.opennoodle.gallery.feature.viewer.ViewerExtras
import de.opennoodle.gallery.feature.viewer.spatial.drawsScenes
import de.opennoodle.gallery.core.rest.extras.MomentPerson
import de.opennoodle.gallery.core.rest.extras.SpatialFacts
import de.opennoodle.gallery.core.rest.extras.VideoMoment
import de.opennoodle.gallery.bench.probe.Point
import android.graphics.Bitmap
import kotlin.math.sqrt
import de.opennoodle.gallery.ui.design.shell.BackGesture
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.timeline.TimelineView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlin.math.min

/** The app's viewer over the grid, its pictures through the app's pipeline: what a tap on a tile opens. */
class ViewerHost(activity: ComponentActivity, stage: FrameLayout, private val grid: TimelineView, core: FakeCore, images: Images, scope: CoroutineScope) {
  private val shown = MutableStateFlow<TimelineState>(TimelineState.Ready(core.first))
  private val timelines = object : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource {
      override val scope = scope
      override val capabilities = setOf(TimelineCapability.Days)
      override val state = shown
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = core.details(rows.toList())
      override fun refresh() = Unit
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }
  private val metrics = activity.resources.displayMetrics
  val viewer = ViewerStage(
    scope, timelines,
    { photo, purpose, side -> images.loader.load(ImageRequest(ImageSubject.Photo.of(photo), purpose, side)).let { ViewerPicture(it.picture, it.isExact) } },
    ClipSources.None, Owner, MutableStateFlow(true), MutableStateFlow(ViewerSettings()), screenSide = { min(metrics.widthPixels, metrics.heightPixels) }, extras = Depths,
  )

  /** The viewer's Spatial button, beside its menu at the top end, in pixels of the window (`ViewerChrome`'s top bar). */
  fun spatialButton(): Point {
    val density = metrics.density
    val insets = grid.rootWindowInsets
    val top = insets?.getInsets(android.view.WindowInsets.Type.systemBars())?.top ?: 0
    val end = insets?.getInsets(android.view.WindowInsets.Type.systemBars())?.right ?: 0
    return Point(grid.width - end - (8 + 48 + 24) * density, top + (8 + 24) * density)
  }

  /** Drawn only while a photo is open, so that the grid's scenes measure the grid alone. */
  private val layer: ComposeView

  init {
    // Seen until the viewer has warmed up, as in the app, and then only while a photo is open.
    layer = ComposeView(activity).apply {
      setContent {
        val order = remember { BackOrder() }
        CompositionLocalProvider(LocalBackOrder provides order) {
          PredictiveBackHandler(order.isWaited) { events ->
            order.go(flow { events.collect { emit(BackGesture(it.progress, it.swipeEdge == BackEventCompat.EDGE_RIGHT)) } })
          }
          ProvideStrings(rememberStringsLoader()) {
            ProvideMotionPolicy {
              CompositionLocalProvider(LocalHaptics provides Haptics(LocalView.current)) {
                // What it covers is not drawn, as in the app.
                GalleryTheme { ViewerOverlay(viewer, { covers -> grid.visibility = if (covers) View.INVISIBLE else View.VISIBLE }, immersive = false) }
                // Closed, it is not drawn at all.
                LaunchedEffect(viewer.opened == null, viewer.isWarm) { if (viewer.opened == null && viewer.isWarm) layer.visibility = View.GONE }
              }
            }
          }
        }
      }
      }
    stage.addView(layer)
  }

  /** The list changed under the grid, and so under the viewer. */
  fun submit(snapshot: IndexSnapshot) {
    shown.value = TimelineState.Ready(snapshot)
  }

  fun open(row: RowKey) {
    layer.visibility = View.VISIBLE
    viewer.open(TimelineScope.Main(), row, { grid })
  }

  fun preload(row: RowKey) = viewer.preload(TimelineScope.Main(), row)

  val isOpen get() = viewer.opened != null

  fun close() {
    viewer.close()
    layer.visibility = View.GONE
  }

  /** Every photo offered in depth, its map made here: a near middle and a far edge, as a portrait has (slice 38). */
  private object Depths : ViewerExtras {
    private val facts = SpatialFacts(isOffered = true, hasChoice = true, choice = null, depthVersion = null, mayChange = true)
    override fun hasSpatial() = drawsScenes
    override suspend fun spatialFacts(photo: AssetDetails) = facts
    override suspend fun depthMap(photo: AssetDetails, facts: SpatialFacts): Bitmap {
      val side = 384
      val pixels = IntArray(side * side) { i ->
        val dx = i % side - side / 2f
        val dy = i / side - side / 2f
        val near = (255 * (1 - sqrt(dx * dx + dy * dy) / (side * .7f))).toInt().coerceIn(0, 255)
        (0xFF shl 24) or (near shl 16) or (near shl 8) or near
      }
      return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }
    override suspend fun refreshDepth(photo: AssetDetails) = Unit
    override suspend fun offer(photo: AssetDetails, offered: Boolean?) = Unit
    override fun mayHaveMoments() = false
    override suspend fun peopleInVideo(photo: AssetDetails): List<MomentPerson>? = null
    override suspend fun moments(person: MomentPerson) = emptyList<VideoMoment>()
    override suspend fun momentPicture(moment: VideoMoment, side: Int): Bitmap = error("none")
    override suspend fun face(person: RemoteId, side: Int): Bitmap = error("none")
  }

  /** The owner of every photo: the bar has what it has in the app. */
  private object Owner : ViewerActions {
    override fun context(photo: AssetDetails, origin: ViewerOrigin) = ViewerContext(AssetFacts(photo.ref, photo.owner, photo.kind), photo.owner, origin)
    override fun handles(action: ViewerAction) = true
    override fun handles(button: ViewerButton) = button != ViewerButton.Edit
    override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = true
    override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = ActOutcome.Done
  }
}
