package de.opennoodle.gallery.feature.library

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.util.UUID

val Phone = DpSize(412.dp, 915.dp)
val PhoneLying = DpSize(915.dp, 412.dp)
val Tablet = DpSize(800.dp, 1280.dp)

/** A window, as a person may have set it up. */
@Composable
fun Window(size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(null)) {
        GalleryTheme { Box(Modifier.testTag("window").background(MaterialTheme.colorScheme.surface)) { content() } }
      }
    }
  }
}

fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!

fun snapshot(size: Int) = IndexSnapshot(
  1, size, null, LongArray(size) { it + 1L }, IntArray(size) { 19_800 - it / 5 },
  IntArray(size) { (0xFF000000 or (0x9FB0C0L + it * 0x030709L and 0xFFFFFF)).toInt() }, IntArray(size), IntArray((size + 4) / 5) { it * 5 },
)

fun details(row: RowKey) = AssetDetails(
  AssetRef(row, RemoteId(1, row.low)), id("me"), AssetKind.Image, "x.jpg", 0, 0, null, null, null, false, false, null, false, false, AssetVisibility.Timeline,
  null, null, null, null, null, null, 0,
)

class FakeSettings(first: AppSettings = AppSettings()) : AppSettingsPort {
  override val state = MutableStateFlow(first)
  override fun change(edit: (AppSettings) -> AppSettings) {
    state.value = edit(state.value)
  }
}

class FakeTimelines : TimelinePort {
  inner class Source(override val scope: TimelineScope) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days)
    override val state = MutableStateFlow(lists[scope] ?: TimelineState.Loading)
    override val changes: Flow<RowChange> = emptyFlow()
    var isClosed = false
    var refreshed = 0
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = rows.map(::details)
    override fun refresh() {
      refreshed++
    }

    override fun close() {
      isClosed = true
    }
  }

  /** What a source of each scope starts with. */
  val lists = HashMap<TimelineScope, TimelineState>()
  val opened = ArrayList<Source>()
  override fun open(scope: TimelineScope) = Source(scope).also { opened += it }
  override suspend fun rowOf(asset: RemoteId): RowKey? = null

  fun open(scope: TimelineScope, photos: Int) {
    lists[scope] = TimelineState.Ready(snapshot(photos))
    for (one in opened) if (one.scope == scope) one.state.value = TimelineState.Ready(snapshot(photos))
  }

  fun openNow(scope: TimelineScope) = opened.filter { it.scope == scope && !it.isClosed }
}

/** Pictures that are there at once, each its own color. */
class DrawnPictures : LibraryPictures {
  val asked = ArrayList<RowKey>()
  override suspend fun load(photo: AssetDetails, side: Int): ImageBitmap {
    asked += photo.ref.row
    val bitmap = Bitmap.createBitmap(side.coerceAtMost(64), side.coerceAtMost(64), Bitmap.Config.ARGB_8888)
    Canvas(bitmap).drawColor(android.graphics.Color.HSVToColor(floatArrayOf((photo.ref.row.low * 47 % 360).toFloat(), .4f, .8f)))
    return bitmap.asImageBitmap()
  }
}

/** Pictures of a list page that never come: the grid draws colors. */
fun pagePictures(): (suspend (List<RowKey>) -> List<AssetDetails>) -> PagePictures {
  val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job() + kotlinx.coroutines.Dispatchers.Unconfined)
  val squares = de.opennoodle.gallery.core.image.Squares(de.opennoodle.gallery.core.image.BitmapGraphics)
  fun tiles(onReady: () -> Unit) = de.opennoodle.gallery.core.image.Tiles(
    scope, de.opennoodle.gallery.core.image.BitmapGraphics, { emptyList() }, { _, _, _ -> kotlinx.coroutines.awaitCancellation() },
    de.opennoodle.gallery.core.image.BitmapGraphics::hash, squares, kotlinx.coroutines.Dispatchers.Unconfined, { 0 }, 1, onReady = onReady,
  )
  return {
    PagePictures(
      de.opennoodle.gallery.ui.timeline.GridPictures(
        {
          de.opennoodle.gallery.core.image.Pages(
            scope, de.opennoodle.gallery.core.image.BitmapGraphics, { emptyList() }, { _, _, _ -> kotlinx.coroutines.awaitCancellation() }, squares,
            kotlinx.coroutines.Dispatchers.Unconfined, { 0 }, 1, onReady = it,
          )
        },
        ::tiles, de.opennoodle.gallery.core.image.ImageBudgets.of(8L shl 30, false),
      ),
      de.opennoodle.gallery.ui.timeline.overview.OverviewTiles(make = ::tiles), de.opennoodle.gallery.ui.timeline.overview.OverviewTiles(make = ::tiles),
    )
  }
}
