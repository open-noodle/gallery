package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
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
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.core.api.MemoryPhoto
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

val Phone = DpSize(412.dp, 915.dp)
val PhoneLying = DpSize(915.dp, 412.dp)
val Tablet = DpSize(800.dp, 1280.dp)

/** A window, as a person may have set it up. */
@Composable
fun Window(size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", policy: MotionPolicy = MotionPolicy.Reduced, content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides policy, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme { Box(Modifier.testTag("window").background(MaterialTheme.colorScheme.surface)) { content() } }
      }
    }
  }
}

fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!
fun at(day: LocalDate): Long = day.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

fun photo(
  name: String, day: LocalDate = LocalDate.of(2021, 6, 1), width: Int? = 3000, height: Int? = 4000, city: String? = null, film: Boolean = false, motion: Boolean = false, favorite: Boolean = false,
) = MemoryPhoto(
  ServerMemoryPhoto(id(name), id("me"), film, "$name.jpg", at(day), at(day), width, height, isFavorite = favorite, motionVideo = if (motion) id("clip of $name") else null).details(), city,
)

fun memory(
  name: String, vararg photos: MemoryPhoto = arrayOf(photo("$name 1"), photo("$name 2"), photo("$name 3")), kind: MemoryKind = MemoryKind.OnThisDay, year: Int? = LocalDate.now().year - 3,
  facts: MemoryFacts = MemoryFacts(kind, year), saved: Boolean = false, day: LocalDate = LocalDate.of(2021, 6, 1),
) = Memory(id(name), facts, saved, day.toEpochDay() * 86_400_000L, photos.toList())

/** Pictures that are there at once, drawn. [missing] have none; with [waits] they come when it is completed. */
class DrawnPictures : MemoryPictures {
  var missing: Set<RemoteId> = emptySet()
  var waits: CompletableDeferred<Unit>? = null
  var inMemory = true
  val full = ArrayList<RemoteId>()
  var closings = 0
  private val drawn = HashMap<RemoteId, Bitmap>()

  private fun of(photo: AssetDetails): Bitmap? {
    val id = photo.ref.remote!!
    if (id in missing) return null
    return drawn.getOrPut(id) {
      val w = ((photo.width ?: 300) / 10).coerceAtLeast(1)
      val h = ((photo.height ?: 400) / 10).coerceAtLeast(1)
      Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap ->
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), color(photo), Color.HSVToColor(floatArrayOf((id.low and 0xff) * 1.4f, .3f, .95f)), Shader.TileMode.CLAMP) }
        Canvas(bitmap).drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
      }
    }
  }

  override fun card(photo: AssetDetails): Bitmap? = if (inMemory) of(photo) else null
  override suspend fun loadCard(photo: AssetDetails, side: Int): Bitmap? {
    waits?.await()
    return of(photo)
  }

  override fun full(photo: AssetDetails): Bitmap? = null
  override suspend fun loadFull(photo: AssetDetails, side: Int): Bitmap? {
    full += photo.ref.remote!!
    waits?.await()
    return of(photo)
  }

  override fun hash(photo: AssetDetails): Bitmap? = null
  override suspend fun loadHash(photo: AssetDetails): Bitmap? = null
  override fun color(photo: AssetDetails): Int = Color.HSVToColor(floatArrayOf((photo.ref.remote!!.high and 0xff) * 1.4f, .45f, .6f))
  override fun playerClosed() {
    closings++
  }
}

class FakeClip : Clip {
  var listener: Clip.Listener? = null
  var isPlaying = false
  var isMuted: Boolean? = null
  var isReleased = false
  override var progress: Float? = null
  override fun start(into: TextureView, listener: Clip.Listener) {
    this.listener = listener
  }

  override fun play(on: Boolean) {
    isPlaying = on
  }

  override fun mute(on: Boolean) {
    isMuted = on
  }

  override fun release() {
    isReleased = true
  }
}

class FakeClips : ClipSources {
  var isThere = true
  val opened = ArrayList<FakeClip>()
  override fun open(photo: AssetDetails): Clip? = if (isThere) FakeClip().also { opened += it } else null
}

class FakeActions : MemoryActions {
  var offers: Map<MemoryAction, Offer> = MemoryAction.entries.associateWith { Offer.Enabled }
  var answer: AppError? = null
  var waits: CompletableDeferred<Unit>? = null
  var visit: TimelineVisit? = TimelineVisit.Elsewhere
  var shares = true
  val done = ArrayList<String>()
  override fun offered(photo: AssetDetails) = offers
  override suspend fun favorite(photo: AssetDetails, on: Boolean): AppError? {
    done += "favorite ${photo.name} $on"
    waits?.await()
    return answer
  }

  override suspend fun share(photo: AssetDetails): Boolean {
    done += "share ${photo.name}"
    return shares
  }

  override suspend fun toTimeline(photo: AssetDetails): TimelineVisit? {
    done += "timeline ${photo.name}"
    return visit
  }
}

class FakeMemories : Memories {
  override val isOn = MutableStateFlow(true)
  override val lane = MutableStateFlow<List<Memory>?>(null)
  val pages = mapOf(true to MutableStateFlow(MemoryPage()), false to MutableStateFlow(MemoryPage()))
  val asked = ArrayList<String>()
  override fun all(saved: Boolean): Flow<MemoryPage> = pages.getValue(saved)
  override suspend fun loadMore(saved: Boolean): AppError? = null.also { asked += "more $saved" }
  override suspend fun refresh(saved: Boolean): AppError? = null.also { asked += "refresh $saved" }
  var known: List<Memory> = emptyList()
  override suspend fun one(id: RemoteId) = known.firstOrNull { it.id == id }
  override suspend fun those(ids: List<RemoteId>) = ids.mapNotNull { id -> known.firstOrNull { it.id == id } }
  override fun again() = Unit
}

class World(scope: CoroutineScope) {
  val memories = FakeMemories()
  val pictures = DrawnPictures()
  val clips = FakeClips()
  val actions = FakeActions()
  val online = MutableStateFlow(true)
  val stage = MemoryStage(scope, memories, pictures, clips, actions, online)
}

/** Cards of a test's own. */
class OneCard(private val rect: RectF? = RectF(40f, 200f, 220f, 430f)) : MemoryCards {
  override val radius = 26f
  override var hidden: RemoteId? = null
  val revealed = ArrayList<RemoteId>()
  override fun art(memory: RemoteId): MemoryArt? = null
  override fun rectOf(memory: RemoteId) = rect
  override suspend fun reveal(memory: RemoteId) {
    revealed += memory
  }
}

/** Suggestions after the memories, as the app has them. */
class SomeExtras(vararg cards: MemoryExtra) : MemoryExtras {
  var all by mutableStateOf(cards.toList())
  val opened = ArrayList<RemoteId>()

  @Composable
  override fun cards() = all

  override fun open(id: RemoteId) {
    opened += id
  }
}

/** A picture of two colors. */
fun extra(name: String, width: Int = 300, height: Int = 300) = MemoryExtra(
  id(name), name, "$name, A trip that just ended",
  Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(0xFFD98E73.toInt())
    canvas.drawRect(0f, height / 2f, width.toFloat(), height.toFloat(), android.graphics.Paint().apply { color = 0xFF4F6D7A.toInt() })
  },
  Icons.Tune,
)
