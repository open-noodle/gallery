package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.Recaps
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.motion.MEMORY_STAY_MILLIS
import de.opennoodle.gallery.ui.music.RecapMusic

/** What the recaps need of the app. */
interface RecapPorts {
  val recaps: Recaps

  /** Somebody's face, [side] pixels wide. Null where there is none now. */
  suspend fun face(person: RemoteId, side: Int): Bitmap?

  /** Hands the last page to another app, as a picture. False when it could not. */
  suspend fun share(poster: Bitmap, name: String): Boolean

  /** For one recap, which closes it. */
  fun music(): RecapMusic = RecapMusic.None

  /** For the memories that are opened together. Its choice is kept apart from the recaps'. */
  fun memoryMusic(): RecapMusic = RecapMusic.None

  /** An app without them. */
  object None : RecapPorts {
    override val recaps = Recaps.None
    override suspend fun face(person: RemoteId, side: Int): Bitmap? = null
    override suspend fun share(poster: Bitmap, name: String) = false
  }
}

/** The recap that is open, of a [year] or, with none, of all time, and the [page] it is to begin at. */
@Stable
class OpenRecap internal constructor(val year: Int?, var page: Int = 0)

/** Runs the clock: which page is seen and how far along it is. The last one stays. */
@Stable
internal class RecapPlay(val count: Int, page: Int = 0, private val stay: () -> Float = { MEMORY_STAY_MILLIS.toFloat() }) {
  var page by mutableIntStateOf(page.coerceIn(0, maxOf(count - 1, 0)))
    private set
  var progress by mutableFloatStateOf(0f)
    private set

  /** How long this page stays. Music makes it end on a beat. */
  private var length = MEMORY_STAY_MILLIS.toFloat()

  /** By the user. */
  var isPaused by mutableStateOf(false)

  /** A finger is down. */
  var isHeld by mutableStateOf(false)

  /** Whoever hears the pages goes on by themselves. */
  var isHeard by mutableStateOf(false)

  /** Something of the app's lies over it. */
  var isCovered by mutableStateOf(false)

  /** Another app is in front. */
  var isAway by mutableStateOf(false)

  /** The music is being chosen: the pages wait, and it is heard. */
  var isChoosing by mutableStateOf(false)

  val isLast get() = page >= count - 1
  val isRunning get() = !isPaused && !isHeld && !isHeard && !isCovered && !isAway && !isChoosing && !isLast

  /** The music waits too. On the last page it goes on. */
  val isSilent get() = isCovered || isAway || !isChoosing && (isPaused || isHeld)

  fun tick(millis: Float) {
    if (!isRunning) return
    // A stall does not take a page with it.
    progress += millis.coerceIn(0f, 100f) / length
    if (progress >= 1f) go(1)
  }

  fun go(step: Int) {
    val to = (page + step).coerceIn(0, maxOf(count - 1, 0))
    if (to == page && step > 0) return
    page = to
    progress = 0f
    length = stay().coerceAtLeast(1_000f)
  }

  /** How full the mark of a page is. */
  fun fill(at: Int): Float = if (at < page || at == page && isLast) 1f else if (at == page) progress else 0f
}
