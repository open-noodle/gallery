package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryPhoto
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.MotionPolicy

/** One photo of a memory, with the pictures of it that are held. */
@Stable
internal class Shot(val photo: MemoryPhoto, val k: Int, private val pictures: MemoryPictures) {
  val details: AssetDetails get() = photo.details
  val isFilm: Boolean get() = details.kind == AssetKind.Video
  val color: Int by lazy(LazyThreadSafetyMode.NONE) { pictures.color(details) }
  val ratio: Float = run {
    val w = details.width ?: 0
    val h = details.height ?: 0
    if (w <= 0 || h <= 0) 0f else (w.toFloat() / h).coerceIn(.2f, 5f)
  }

  var sharp by mutableStateOf<Bitmap?>(null)
    private set
  var under by mutableStateOf<Bitmap?>(null)
    private set
  var hash by mutableStateOf<Bitmap?>(null)
    private set
  val swap = Animatable(1f)

  /** The page it is on. */
  lateinit var sheet: Sheet

  /** It could not be had, so nobody waits for it. */
  var failed by mutableStateOf(false)
    private set

  /** Neither the video nor the moving part can be had now. */
  var noClip by mutableStateOf(false)

  /** How much of its time has passed. Runs a little past 1 while the next one fades in over it. */
  var t by mutableFloatStateOf(0f)

  /** The best picture in memory right now. Null where only its color is known. */
  val best: Bitmap? get() = sharp ?: low
  private val low: Bitmap? get() = pictures.full(details) ?: pictures.card(details) ?: hash ?: pictures.hash(details)

  fun shape(of: Bitmap): Float = if (ratio > 0f) ratio else of.width.toFloat() / of.height

  /** Nothing is decoded here: what is at hand is taken before it is first drawn. */
  fun take() {
    if (sharp == null) sharp = pictures.full(details)
  }

  suspend fun loadSmall() {
    if (hash == null) hash = pictures.loadHash(details)
    if (best == null || best === hash) pictures.loadCard(details, SMALL)
  }

  suspend fun load(side: Int) {
    if (hash == null) hash = pictures.loadHash(details)
    val new = pictures.loadFull(details, side)
    failed = new == null
    if (new != null) sharp = new
  }

  /** The same, for the one that is seen: what comes fades in over what there was. */
  suspend fun sharpen(side: Int, policy: MotionPolicy) {
    val before = best
    val new = pictures.loadFull(details, side)
    failed = new == null
    if (new == null || new === sharp) return
    under = before
    sharp = new
    swap.snapTo(0f)
    policy.fading { swap.animateTo(1f, policy.fade(Duration.Quick)) }
    under = null
  }

  fun drop() {
    sharp = null
    under = null
  }

  private companion object {
    const val SMALL = 320
  }
}

@Stable
internal class Reel(val memory: Memory, pictures: MemoryPictures, isCollage: Boolean) {
  val shots = memory.photos.mapIndexed { k, photo -> Shot(photo, k, pictures) }
  var at by mutableIntStateOf(0)
  val shot: Shot get() = shots[at]

  /** On its way from one photo of a page to another. */
  var arriving by mutableStateOf<Float?>(null)

  /** Up to which photo the page that is seen is filled. */
  val seen: Float get() = arriving ?: at.toFloat()

  init {
    val pages = if (isCollage) CollagePage.pages(shots.map { CollagePhoto(it.details) }) else shots.map { CollagePage(CollagePage.Kind.Single, it.k, 1) }
    for (page in pages) Sheet(page, shots.slice(page.photos)).let { sheet -> sheet.shots.forEach { it.sheet = sheet } }
  }
}

/** Where a step leads. */
internal sealed interface Step {
  data class Photo(val k: Int) : Step
  data class Memory(val to: Int, val atLast: Boolean) : Step

  /** There is nothing before the first. */
  data object Again : Step
}

/** Which memories are open, and which one and which photo of it is seen. One past the last is the closing page. */
@Stable
class MemoryPlay internal constructor(
  val memories: List<Memory>,
  at: Int,
  photo: Int,
  internal val cards: MemoryCards?,
  private val pictures: MemoryPictures,
  /** Photos share pages. */
  private val isCollage: Boolean = true,
) {
  init {
    require(memories.isNotEmpty())
  }

  private val reels = HashMap<Int, Reel>()

  var at by mutableIntStateOf(at.coerceIn(0, memories.size))
    internal set

  /** The photo of the current memory. */
  val photo: Int get() = now?.at ?: 0

  internal val isAtEnd: Boolean get() = at == memories.size

  /** The card everything goes back to. */
  internal val card: Memory get() = memories[at.coerceAtMost(memories.lastIndex)]

  internal fun reel(k: Int): Reel? = if (k in memories.indices) reels.getOrPut(k) { Reel(memories[k], pictures, isCollage) } else null

  internal val now: Reel? get() = reel(at)

  internal fun loaded(): List<Shot> = reels.values.flatMap { it.shots }

  init {
    now?.let { it.at = photo.coerceIn(0, it.shots.lastIndex) }
  }

  internal fun step(by: Int): Step {
    val reel = now ?: return if (by < 0) Step.Memory(memories.lastIndex, true) else Step.Again
    return when {
      reel.at + by in reel.shots.indices -> Step.Photo(reel.at + by)
      by > 0 -> Step.Memory(at + 1, false)
      at > 0 -> Step.Memory(at - 1, true)
      else -> Step.Again
    }
  }

  /** Puts a memory at its first photo, or its last, before it is seen. */
  internal fun rewind(k: Int, atLast: Boolean = false) {
    val reel = reel(k) ?: return
    reel.at = if (atLast) reel.shots.lastIndex else 0
    reel.arriving = null
    reel.shot.t = 0f
    reel.shot.take()
  }

  /** What comes next, wherever it is. */
  internal fun ahead(count: Int): List<Shot> {
    val out = ArrayList<Shot>(count)
    var k = at
    var i = (now ?: return out).at + 1
    while (out.size < count) {
      val reel = reel(k) ?: break
      if (i < reel.shots.size) out += reel.shots[i++] else {
        k++
        i = 0
      }
    }
    return out
  }

  internal fun before(): Shot? = now?.let { it.shots.getOrNull(it.at - 1) } ?: reel(at - 1)?.shots?.last()
}
