package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.api.SlideshowOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/**
 * Which slide follows which, over a list of [size] (`slideshow.page.dart`, `nextIndexAfter`). Forward and Backward wrap at the end
 * when [repeat] is on and end there otherwise. Shuffle goes once through every slide in a random order and, with [repeat], through
 * another one: Flutter picks a random slide each time instead, which repeats some and never ends.
 */
class SlideOrder(val order: SlideshowOrder, val repeat: Boolean, val seed: Long, round: Int = 0) {
  /** How many times Shuffle went through all of them; kept across process death with [seed]. */
  var round = round
    private set
  private var shuffled: IntArray = IntArray(0)
  private var placeOf: IntArray = IntArray(0)
  private var shuffledFor = -1 to -1

  /** The slide that ended the last round, while the new one has not moved on from its first: asked again, it answers the same. */
  private var endedRound = -1

  /** The slide after [at], skipping what [skip] says; null where the slideshow ends. */
  fun next(at: Int, size: Int, skip: (Int) -> Boolean = { false }): Int? {
    if (size <= 0) return null
    var from = at.coerceIn(0, size - 1)
    repeat(size) {
      val candidate = step(from, size) ?: return null
      if (!skip(candidate)) return candidate
      from = candidate
    }
    return null
  }

  /** The first slide to show: [at] itself unless it is skipped. */
  fun first(at: Int, size: Int, skip: (Int) -> Boolean = { false }): Int? {
    if (size <= 0) return null
    val start = at.coerceIn(0, size - 1)
    return if (!skip(start)) start else next(start, size, skip)
  }

  private fun step(at: Int, size: Int): Int? = when (order) {
    SlideshowOrder.Forward -> if (at + 1 < size) at + 1 else if (repeat) 0 else null
    SlideshowOrder.Backward -> if (at - 1 >= 0) at - 1 else if (repeat) size - 1 else null
    SlideshowOrder.Shuffle -> shuffleStep(at, size)
  }

  private fun shuffleStep(at: Int, size: Int): Int? {
    if (size == 1) return if (repeat) 0 else null
    ensure(size)
    if (at == endedRound && shuffled[0] != at) return shuffled[0]
    endedRound = -1
    val place = placeOf[at]
    if (place + 1 < size) return shuffled[place + 1]
    if (!repeat) return null
    round++
    ensure(size)
    // A new round does not begin with the slide that ended the last.
    if (shuffled[0] == at) {
      shuffled[0] = shuffled[1].also { shuffled[1] = shuffled[0] }
      placeOf[shuffled[0]] = 0
      placeOf[shuffled[1]] = 1
    }
    endedRound = at
    return shuffled[0]
  }

  private fun ensure(size: Int) {
    if (shuffledFor == size to round) return
    val random = Random(seed * 31 + round)
    val made = IntArray(size) { it }
    for (i in size - 1 downTo 1) {
      val j = random.nextInt(i + 1)
      made[i] = made[j].also { made[j] = made[i] }
    }
    shuffled = made
    placeOf = IntArray(size).also { inverse -> made.forEachIndexed { place, slide -> inverse[slide] = place } }
    shuffledFor = size to round
  }
}

/** What the clock needs to know of the slides on screen, and what it asks of them. */
interface SlideHost {
  /** The slide after [index], or null when the slideshow ends after it. */
  fun nextAfter(index: Int): Int?

  /** Where the video of [index] is, in milliseconds; null where it is no video that plays. */
  fun videoPosition(index: Int): Long?

  fun isVideoEnded(index: Int): Boolean

  /** The slideshow starts or stops: the video of [index] with it. */
  fun playing(index: Int, on: Boolean)

  /** [index] is to be shown, coming from [from]; the host calls [SlideClock.shown] once it is. */
  fun show(index: Int, from: Int)
}

/**
 * The slideshow's clock (`slideshow_controller.dart`). Each slide has its time; a video plays to its end, and its time only watches
 * that it does not stall. Time is given by [tick], so that a test is its own clock. Main thread.
 */
class SlideClock(slideMs: Long, start: Int, private val host: SlideHost) {
  var current = start
    private set

  /** Null when the slideshow ends after [current]. */
  var next: Int? = start
    private set

  /** The user paused it, or it came to its end. */
  var paused = false
    private set

  /** It came to its end: nothing follows. */
  var ended = false
    private set

  /** Each slide zooms the other way than the one before. */
  var zoomOut = true
    private set

  /** How much of the current slide's time has passed, 0 to 1. */
  var progress = 0f
    private set

  /** A new slide every time this changes; the screen draws anew. */
  var version = 0
    private set

  private var lastVideoPosition = 0L

  /** Changing it mid-slide goes on from the same share at the new pace. */
  var slideMs: Long = slideMs.coerceAtLeast(1)
    set(value) {
      field = value.coerceAtLeast(1)
    }

  /** Shows the first slide. */
  fun begin() = goToNext()

  fun tick(elapsedMs: Long) {
    if (paused || elapsedMs <= 0) return
    progress = (progress + elapsedMs.toFloat() / slideMs).coerceAtMost(1f)
    if (progress >= 1f) elapsed()
  }

  fun pause() {
    if (paused) return
    paused = true
    host.playing(current, false)
    version++
  }

  fun resume() {
    paused = false
    ended = false
    version++
    if (host.isVideoEnded(current)) {
      goToNext()
      return
    }
    if (progress >= 1f) progress = 0f
    host.playing(current, true)
  }

  /** Now, without waiting for the slide's time; at the end it stops. */
  fun goToNext() {
    val target = next
    if (target == null) {
      paused = true
      ended = true
      version++
      return
    }
    host.show(target, current)
  }

  /** [index] is on screen now: by the clock, or because the user swiped there. Its time starts anew. */
  fun shown(index: Int) {
    current = index
    next = host.nextAfter(index)
    zoomOut = !zoomOut
    // A video plays when it is reached, so the slideshow does too.
    if (host.videoPosition(index) != null) {
      paused = false
      ended = false
    }
    lastVideoPosition = host.videoPosition(index) ?: 0L
    progress = 0f
    version++
  }

  /** The video of the current slide ended. */
  fun videoEnded() {
    if (!paused) goToNext()
  }

  /** The order or the list changed: what follows is asked again. */
  fun recalculate() {
    next = host.nextAfter(current)
    version++
  }

  /** The list moved under it: [index] is where its slide is now. */
  fun moved(index: Int) {
    if (index == current) return
    current = index
    next = host.nextAfter(index)
    version++
  }

  private fun elapsed() {
    val position = host.videoPosition(current)
    if (position != null && position != lastVideoPosition) {
      // The video goes on; its time starts again in case it stalls later.
      lastVideoPosition = position
      progress = 0f
      return
    }
    goToNext()
  }
}

/**
 * The time between two frames that the clock is given. Frames stop while the app is not seen: the first one after it is one frame,
 * as the memory player counts it, or the slide would end at once.
 */
internal fun frameStep(last: Long, now: Long): Long = (now - last).coerceAtMost(FRAME_MOST_MS)

private const val FRAME_MOST_MS = 64L

/** A slideshow, as it is kept across process death: ids and the shuffle's seed, never photos. */
@Serializable
data class OpenShow(
  val scope: TimelineScope,
  val row: RowKey?,
  val seed: Long,
  val round: Int = 0,
  val paused: Boolean = false,
) {
  fun save(): String = Json.encodeToString(this)

  companion object {
    fun restore(saved: String): OpenShow? = runCatching { Json.decodeFromString<OpenShow>(saved) }.getOrNull()
  }
}

/** How far a slide has zoomed (`slideshow_slide.widget.dart`, Ken Burns): 1 to [SLIDE_ZOOM] or back, none with reduced motion. */
fun slideZoom(progress: Float, zoomOut: Boolean, reduced: Boolean): Float {
  if (reduced) return 1f
  val t = progress.coerceIn(0f, 1f)
  return 1f + (SLIDE_ZOOM - 1f) * if (zoomOut) 1f - t else t
}

const val SLIDE_ZOOM = 1.1f
