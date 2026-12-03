package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.shell.BackGesture
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.timeline.PhotoPlaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import java.util.UUID

val me = id("me")
fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!
fun row(n: Long) = RowKey(0, n)

fun photo(
  n: Long,
  owner: RemoteId? = me,
  kind: AssetKind = AssetKind.Image,
  visibility: AssetVisibility = AssetVisibility.Timeline,
  device: Boolean = false,
  remote: Boolean = true,
  favorite: Boolean = false,
  stack: RemoteId? = null,
  motion: Boolean = false,
  deleted: Boolean = false,
) = AssetDetails(
  AssetRef(row(n), if (remote) RemoteId(1, n) else null, if (device) DeviceKey("external_primary", "1", n) else null), owner, kind, "IMG_$n.jpg",
  1_764_590_400_000 + n * 60_000, 1_764_590_400_000 + n * 60_000, 4000, 3000, if (kind == AssetKind.Video) 61_000 else null, favorite, false,
  if (motion) RemoteId(2, n) else null, motion, false, visibility, if (deleted) 1L else null, null, stack, null, null, null, 0,
)

fun list(vararg rows: Long) = IndexSnapshot(
  rows.size.toLong() + rows.sum(), rows.size, null, rows, IntArray(rows.size) { 20_000 }, IntArray(rows.size) { 0xFF336699.toInt() }, IntArray(rows.size),
  if (rows.isEmpty()) IntArray(0) else intArrayOf(0),
)

/** A timeline the test moves: its list, and what each row is. */
class FakeTimelines : TimelinePort {
  val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
  val photos = HashMap<RowKey, AssetDetails>()
  val stacks = HashMap<RemoteId, List<AssetDetails>>()
  var opened = 0
  var closed = 0

  fun show(vararg photos: AssetDetails) {
    for (one in photos) this.photos[one.ref.row] = one
    val shown = list(*photos.map { it.ref.row.low }.toLongArray())
    // Videos are marked as the database marks them.
    val flags = IntArray(photos.size) { if (photos[it].kind == AssetKind.Video) de.opennoodle.gallery.core.api.TileFlags.VIDEO else 0 }
    state.value = TimelineState.Ready(shown.with(shown.version, shown.colors, flags))
  }

  override fun open(scope: TimelineScope): TimelineSource {
    opened++
    return object : TimelineSource {
      override val scope = scope
      override val capabilities = emptySet<de.opennoodle.gallery.core.api.TimelineCapability>()
      override val state = this@FakeTimelines.state
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = rows.mapNotNull { photos[it] }
      override suspend fun stack(stack: RemoteId) = stacks[stack].orEmpty()
      override fun refresh() = Unit
      override fun close() {
        closed++
      }
    }
  }

  override suspend fun rowOf(asset: RemoteId): RowKey? = null
}

/** Pictures that are there at once, each its own color. [inexact]: other sizes stand in, as offline. */
class FakePictures(var inexact: Boolean = false, var missing: Boolean = false) : ViewerPictures {
  val asked = ArrayList<Pair<RowKey, ImagePurpose>>()
  val made = ArrayList<Bitmap>()
  override suspend fun load(photo: AssetDetails, purpose: ImagePurpose, side: Int): ViewerPicture {
    asked += photo.ref.row to purpose
    // As a server answers for a photo whose small pictures it has not made yet.
    if (missing) throw IllegalStateException("not there")
    val bitmap = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).also { made += it }
    Canvas(bitmap).drawColor(Color.HSVToColor(floatArrayOf(photo.ref.row.low * 40f % 360, .5f, .8f)))
    return ViewerPicture(bitmap, isExact = !inexact)
  }
}

/** Appendix B as the app has it, recording what is asked. */
class FakeActions(var online: Boolean = true, var readOnly: Boolean = false) : ViewerActions {
  val acts = ArrayList<Pair<ViewerAct, AssetDetails>>()
  var outcome: ActOutcome = ActOutcome.Done
  override fun context(photo: AssetDetails, origin: ViewerOrigin) =
    ViewerContext(AssetFacts(photo.ref, photo.owner, photo.kind, photo.visibility, photo.deletedAt != null, photo.isFavorite, photo.stack), me, origin, isOnline = online, readOnly = readOnly)
  /** Slideshow and Cast, which a slice adds, are handled once listed here. */
  var also = emptySet<ViewerAction>()
  override fun handles(action: ViewerAction) = action != ViewerAction.Slideshow && action != ViewerAction.Cast || action in also
  override fun handles(button: ViewerButton) = button != ViewerButton.Edit
  override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = photo.ref.remote != null
  override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome {
    acts += act to photo
    return outcome
  }
}

/** Where tiles are: one row of 100-pixel cells at the top, in the order of [rows]. */
class FakePlaces(private val rows: () -> List<RowKey>) : PhotoPlaces {
  val hiddenSeen = ArrayList<RowKey?>()
  val revealed = ArrayList<RowKey>()
  override fun rectOf(row: RowKey): RectF? = rows().indexOf(row).takeIf { it in 0..3 }?.let { RectF(it * 100f, 0f, it * 100f + 100, 100f) }
  override fun reveal(row: RowKey): Boolean {
    revealed += row
    return true
  }
  override val corner = 8f
  override var hidden: RowKey? = null
    set(value) {
      field = value
      hiddenSeen += value
    }
}

class Scene(scope: CoroutineScope, casting: de.opennoodle.gallery.core.api.Casting = de.opennoodle.gallery.core.api.Casting.None, clips: ClipSources = ClipSources.None) {
  val timelines = FakeTimelines()
  val pictures = FakePictures()
  val actions = FakeActions()
  val online = MutableStateFlow(true)
  val settings = MutableStateFlow(ViewerSettings())
  val stage = ViewerStage(scope, timelines, pictures, clips, actions, online, settings, { 1080 }, casting) { edit -> settings.value = edit(settings.value) }
  var covers = false
  val places = FakePlaces { timelines.photos.keys.sortedBy { it.low } }
}

val Phone = DpSize(412.dp, 915.dp)

/** The window, with back as the shell has it. */
@Composable
fun Window(size: DpSize = Phone, rtl: Boolean = false, content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.LayoutDirection(if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    val order = remember { BackOrder() }
    CompositionLocalProvider(LocalBackOrder provides order) {
      PredictiveBackHandler(order.isWaited) { events ->
        order.go(flow { events.collect { emit(BackGesture(it.progress, it.swipeEdge == BackEventCompat.EDGE_RIGHT)) } })
      }
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Full, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme { Box(Modifier.fillMaxSize()) { content() } }
        }
      }
    }
  }
}

fun album(name: String) = de.opennoodle.gallery.core.api.Album(
  id(name), name, "", 0L, 0L, null, true, de.opennoodle.gallery.core.api.AlbumOrder.NewestFirst, 1, null, null, null, null, false,
)
