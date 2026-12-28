package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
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
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.MemoryPhoto
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.FilmOrder
import de.opennoodle.gallery.core.model.create.FilmServer
import de.opennoodle.gallery.core.model.create.MadeFilm
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.music.OwnSong
import de.opennoodle.gallery.ui.music.RecapMusic
import de.opennoodle.gallery.ui.music.RecapSong
import de.opennoodle.gallery.ui.music.RecapTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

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
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme { Box(Modifier.testTag("window").background(MaterialTheme.colorScheme.surface)) { content() } }
      }
    }
  }
}

val Savable = object : SaverScope {
  override fun canBeSaved(value: Any) = true
}

fun id(number: Int) = RemoteId(0x4000, number.toLong())
fun video(number: Int, seconds: Double = 20.0) = CreatePhoto(id(number), 400, 300, seconds = seconds)
fun photos(numbers: IntRange, width: Int = 400, height: Int = 300) = numbers.map { CreatePhoto(id(it), width, height) }

/** One color, or with [lower] another in its lower half. */
fun picture(width: Int, height: Int, rgb: Int, lower: Int = rgb): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
  val canvas = Canvas(bitmap)
  canvas.drawColor(CollageDrawing.opaque(rgb))
  canvas.drawRect(0f, height / 2f, width.toFloat(), height.toFloat(), Paint().apply { color = CollageDrawing.opaque(lower) })
}

fun memoryPhoto(number: Int, isVideo: Boolean = false, visibility: AssetVisibility = AssetVisibility.Timeline) =
  MemoryPhoto(ServerMemoryPhoto(id(number), id(1), isVideo, "$number.jpg", width = 400, height = 300).details().let { if (visibility == it.visibility) it else it.copy(visibility) })

fun memory(number: Int, vararg photos: MemoryPhoto) = Memory(id(number), MemoryFacts(MemoryKind.OnThisDay, 2023), false, 0, photos.toList())

private fun de.opennoodle.gallery.core.api.AssetDetails.copy(visibility: AssetVisibility) = de.opennoodle.gallery.core.api.AssetDetails(
  ref, owner, kind, name, createdAt, localDateTime, width, height, durationMs, isFavorite, isEdited, motionVideo, isMotion, isAnimated, visibility, deletedAt, uploadedAt, stack,
  library, thumbHash, deviceVersion, orientation,
)

/** An app that answers as it is told to. */
class FakePorts(override val scope: CoroutineScope) : CreatePorts {
  val lane = MutableStateFlow<List<Memory>?>(null)
  override val memories = object : Memories by Memories.None {
    override val lane = this@FakePorts.lane
  }
  val asked = ArrayList<String>()
  val answers = HashMap<String, Result<Described>>()

  /** Sentences that wait until they are completed. */
  val held = HashMap<String, CompletableDeferred<Unit>>()
  val pictured = ArrayList<Pair<RemoteId, CreatePictureSize>>()
  var onPicture: suspend (CreatePhoto, CreatePictureSize) -> Bitmap = { photo, _ -> picture(40, 30, COLORS[(photo.id.low % COLORS.size).toInt()]) }
  val saved = ArrayList<Pair<ByteArray, String>>()
  var onSave: suspend () -> CollageOutcome = { CollageOutcome.Uploaded }
  override val films = MutableStateFlow<FilmShelf?>(null)
  val music = FakeMusic()
  override fun music(): RecapMusic = music
  val tapes = HashMap<RemoteId, Tape>()
  override fun video(photo: CreatePhoto): FilmPlayer? = tapes[photo.id]

  val filmed = ArrayList<RemoteId>()
  override fun filmed(suggestion: RemoteId) {
    filmed += suggestion
  }

  override fun title(memory: Memory) = "3 years ago"

  override suspend fun describe(text: String, language: String?): Described {
    asked += "$text $language"
    held[text]?.await()
    return (answers[text] ?: Result.failure(AppException(AppError.Gone))).getOrThrow()
  }

  override suspend fun picture(photo: CreatePhoto, size: CreatePictureSize): Bitmap {
    pictured += photo.id to size
    return onPicture(photo, size)
  }

  override suspend fun save(jpeg: ByteArray, name: String): CollageOutcome {
    saved += jpeg to name
    return onSave()
  }

  companion object {
    val COLORS = intArrayOf(0x7A9E9F, 0xD98E73, 0x4F6D7A, 0xE3B23C, 0x8E7DBE, 0x5B8E7D)
  }
}

/** A server that makes films, or answers as it is told to. */
class FakeFilms : FilmServer {
  var answer: () -> List<MadeFilm> = { made }
  var made = emptyList<MadeFilm>()
  val orders = ArrayList<FilmOrder>()
  var refuses = false
  var asked = 0

  /** Once, while an answer is under way. */
  var meanwhile: (suspend () -> Unit)? = null

  override suspend fun films(): List<MadeFilm> {
    asked++
    val now = answer()
    meanwhile?.let {
      meanwhile = null
      it()
    }
    return now
  }

  override suspend fun make(order: FilmOrder): MadeFilm {
    if (refuses) throw AppException(AppError.Quota)
    orders += order
    return MadeFilm(id(900 + orders.size), order.title, MadeFilm.Stage.Making).also { made = listOf(it) + made }
  }
}

/** Plays nothing, and does what it is told at once. */
class Tape : FilmPlayer {
  override var onChange: () -> Unit = {}
  override var onInterrupted: () -> Unit = {}
  override var isReady = true
  override var hasFailed = false
  override var isBusy = false
  override var isPlaying = false
  override var position = 0.0
  override var duration: Double? = 20.0
  var loudness = 0.0
  val jumps = ArrayList<Double>()
  var isReleased = false
  var isSeen = false

  override fun showIn(view: TextureView) {
    isSeen = true
  }

  override fun jump(seconds: Double) {
    jumps += seconds
    position = seconds
  }

  override fun play(on: Boolean) {
    isPlaying = on
  }

  override fun loudness(share: Double) {
    loudness = share
  }

  override fun release() {
    isReleased = true
  }
}

val Neon = RecapTrack("neon", 112, 755_968)

/** Silent, and at [at] when that is set. */
class FakeMusic : RecapMusic {
  override var tracks by mutableStateOf(listOf(Neon))
  override var own by mutableStateOf<OwnSong?>(null)
  override val hasFailed = false
  override var chosen by mutableStateOf<RecapSong?>(null)
  override val suited: RecapTrack? = null
  override val isPicked = false
  var isPaused = true
  var at: Double? = null
  var restarts = 0
  var closings = 0
  var onFile: () -> ByteArray? = { chosen?.id?.encodeToByteArray() }
  override fun choose(song: RecapSong?) {
    chosen = song
  }

  override fun suggest(track: String) = Unit
  override fun choosePicked() = Unit
  override suspend fun add(uri: Uri) = Unit
  override suspend fun play() = Unit
  override fun pause(on: Boolean) {
    isPaused = on
  }

  var loudness = 1.0
  override fun soften(loudness: Double) {
    this.loudness = loudness
  }

  override fun stay(wanted: Float) = wanted
  override fun restart() {
    restarts++
  }

  override fun position(last: Double) = at
  override suspend fun file(most: Int) = onFile()
  override fun close() {
    closings++
  }
}
