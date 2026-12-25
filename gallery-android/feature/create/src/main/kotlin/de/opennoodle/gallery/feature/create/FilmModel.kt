package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.FilmOrder
import de.opennoodle.gallery.ui.music.RecapMusic
import de.opennoodle.gallery.ui.music.RecapSong
import de.opennoodle.gallery.ui.music.RecapTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.coroutines.CoroutineContext

/**
 * One film on screen: its photos and how it looks, the preview, and sending it to the server. [start] has [Film.MIN_PHOTOS] or more.
 * Pictures are drawn in [work].
 */
class FilmModel(
  val ports: CreatePorts, val shelf: FilmShelf, start: Route.Film, val music: RecapMusic, private val work: CoroutineContext = Dispatchers.Default, kept: Kept? = null,
) {
  enum class Sending { None, Busy, Failed, Sent }

  /** What outlives the process. */
  @Serializable
  data class Kept(val chosen: List<RemoteId>, val shape: Film.Shape, val pace: Film.Pace, val title: String, val made: List<RemoteId>)

  val photos = start.photos.take(Film.MAX_PHOTOS)

  /** In the order of [photos]. */
  var chosen by mutableStateOf(kept?.chosen ?: photos.map { it.id })
    private set
  var shape by mutableStateOf(kept?.shape ?: Film.Shape.suggested(photos.map { it.size }))
    private set
  var pace by mutableStateOf(kept?.pace ?: Film.Pace.Easy)
    private set
  var title by mutableStateOf((kept?.title ?: start.title).take(LONGEST_TITLE))
    private set
  var sending by mutableStateOf(Sending.None)
    private set

  /** The films made on this page. */
  var made by mutableStateOf(kept?.made.orEmpty())
    private set

  /** In [shape], for the preview. */
  val frames = mutableStateMapOf<RemoteId, Bitmap>()
  var titlePicture by mutableStateOf<Bitmap?>(null)
    private set

  /** For the strip. */
  val small = mutableStateMapOf<RemoteId, Bitmap>()
  var time by mutableDoubleStateOf(0.0)
    private set
  var isPlaying by mutableStateOf(false)
    private set
  private var last: Long? = null

  init {
    require(photos.size >= Film.MIN_PHOTOS)
    drawTitle()
  }

  private val loop: RecapTrack? get() = music.chosen as? RecapTrack
  val film: Film get() = Film(chosen.size, pace.hold(loop?.beat))
  val canMake: Boolean get() = chosen.size >= Film.MIN_PHOTOS && sending != Sending.Busy && sending != Sending.Sent

  /** What the preview shows. */
  val shown: Double get() = if (!isPlaying && time == 0.0) POSTER else time

  // How it looks. A film that is changed after it was sent is another film.

  fun toggle(id: RemoteId) {
    val next = photos.map { it.id }.filter { if (it == id) id !in chosen else it in chosen }
    // A film has a photo to show.
    if (next.isEmpty()) return
    chosen = next
    changed()
  }

  fun shapeTo(next: Film.Shape) {
    if (next == shape) return
    shape = next
    // Those of the other shape are of no use, and thirty of them are large.
    frames.clear()
    drawTitle()
    changed()
  }

  fun paceTo(next: Film.Pace) {
    if (next == pace) return
    pace = next
    changed()
  }

  fun titleTo(next: String) {
    val short = next.take(LONGEST_TITLE)
    if (short == title) return
    title = short
    drawTitle()
    changed()
  }

  /** Another song, which begins at its beginning. */
  fun songChanged() {
    time = 0.0
    changed()
  }

  private fun changed() {
    if (sending != Sending.Busy) sending = Sending.None
  }

  private val name: String get() = title.trim()

  private fun drawTitle() {
    titlePicture = if (name.isEmpty()) null else FilmDrawing.title(name, shape, FilmDrawing.PREVIEW)
  }

  /** The photos in the film that are not here yet, two at a time. One that cannot be had stays black until it is asked for again. */
  suspend fun load() = coroutineScope {
    val shape = shape
    val places = Semaphore(2)
    for (photo in photos) if (photo.id in chosen && photo.id !in frames) launch { places.withPermit { frameOf(photo, shape)?.let { frames[photo.id] = it } } }
  }

  private suspend fun frameOf(photo: CreatePhoto, shape: Film.Shape): Bitmap? {
    val picture = ports.pictureOrNull(photo, CreatePictureSize.Page) ?: return null
    return withContext(work) {
      try {
        FilmDrawing.frame(picture, shape)
      } catch (_: OutOfMemoryError) {
        null
      }
    }
  }

  suspend fun loadSmall(photo: CreatePhoto) {
    if (photo.id !in small) ports.pictureOrNull(photo, CreatePictureSize.Small)?.let { small[photo.id] = it }
  }

  // The preview.

  fun play() {
    if (time == 0.0) music.restart()
    music.pause(false)
    last = null
    isPlaying = true
  }

  fun stop() {
    isPlaying = false
    music.pause(true)
  }

  /** The music leads: that is what the photos change to. [now] in nanoseconds. */
  fun tick(now: Long) {
    if (!isPlaying) return
    val passed = last?.let { maxOf(0, now - it) / 1e9 } ?: 0.0
    last = now
    time = music.position(time) ?: (time + passed)
    if (time < film.length) return
    stop()
    time = 0.0
  }

  /** The song is heard while one is chosen. */
  fun chooseMusic(isOpen: Boolean) {
    stop()
    time = 0.0
    if (isOpen) music.pause(false)
  }

  /** In the app's scope: it is sent also when the page is left. */
  fun make(): Job? {
    if (!canMake) return null
    stop()
    sending = Sending.Busy
    val sent = design()
    val hold = film.hold
    val samples = loop?.samples
    return ports.scope.launch {
      val ended = try {
        val song = music.file(FilmOrder.LARGEST_FILE)
        val picture = if (sent.name.isEmpty()) null else withContext(work) { FilmDrawing.titleFile(sent.name, sent.shape) }
        made = listOf(shelf.make(FilmOrder(sent.chosen, sent.shape, hold, sent.name, picture, song, samples)).id) + made
        Sending.Sent
      } catch (e: CancellationException) {
        sending = Sending.Failed
        throw e
      } catch (_: Exception) {
        Sending.Failed
      } catch (_: OutOfMemoryError) {
        Sending.Failed
      }
      // What was changed meanwhile is another film.
      sending = if (ended == Sending.Sent && design() != sent) Sending.None else ended
    }
  }

  private data class Design(val chosen: List<RemoteId>, val shape: Film.Shape, val pace: Film.Pace, val name: String, val song: RecapSong?)

  private fun design() = Design(chosen, shape, pace, name, music.chosen)

  companion object {
    const val LONGEST_TITLE = 80

    /** Where the preview stands before it is played: with the title, which is not there at the very start. */
    const val POSTER = 1.2

    /** How it looks outlives the process; its pictures are loaded again. */
    fun saver(restore: (Kept) -> FilmModel): Saver<FilmModel, String> = Saver(
      save = { Json.encodeToString(Kept.serializer(), Kept(it.chosen, it.shape, it.pace, it.title, it.made)) },
      restore = { restore(Json.decodeFromString(Kept.serializer(), it)) },
    )
  }
}
