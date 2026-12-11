package de.opennoodle.gallery.bench.probe

import kotlin.math.PI
import kotlin.math.sin

/** In pixels of the activity's window. */
data class Point(val x: Float, val y: Float)

data class Area(val left: Float, val top: Float, val width: Float, val height: Float) {
  fun at(fx: Float, fy: Float) = Point(left + width * fx, top + height * fy)
}

enum class TouchAction { Down, Move, PointerDown, PointerUp, Up, Cancel }

class Touch(val action: TouchAction, val points: List<Point>)

sealed interface Back {
  data class Started(val at: Point) : Back
  data class Progressed(val at: Point, val progress: Float) : Back
  data object Committed : Back
  data object Cancelled : Back
}

interface FrameClock {
  /** Waits for the next frame, in ms of [now]. */
  suspend fun frame(): Long
  val now: Long
}

/** Where a scrubber's handle is, in pixels of the window. */
interface ScrubHandle {
  val x: Float
  val y: Float
  val top: Float
  val bottom: Float
}

/** Fraction of the track over fraction of the time. */
object ScrubPath {
  val sweep: (Float) -> Float = { it }
  val shake: (Float) -> Float = { .5f + .45f * sin(it * 6 * PI.toFloat()) }
  val steps: (Float) -> Float = { (it * 8).toInt() / 8f }
}

/**
 * Drives the touch path of one window, one event a frame. The events skip the system's input pipeline, so touch latency
 * is not measured (spec section 9).
 */
class Gestures(
  private val area: () -> Area,
  private val density: Float,
  private val longPressMs: Long,
  private val clock: FrameClock,
  private val rest: suspend (Long) -> Unit,
  private val touch: (Touch) -> Unit,
  private val back: (Back) -> Unit,
) {
  val screen get() = area()

  fun dp(value: Float) = value * density

  suspend fun pause(ms: Long) = rest(ms)

  /** Waits until [until] holds, checked once a frame. False when it did not in time. */
  suspend fun await(timeoutMs: Long, until: () -> Boolean): Boolean {
    val t0 = clock.now
    while (!until()) {
      if (clock.now - t0 >= timeoutMs) return false
      clock.frame()
    }
    return true
  }

  suspend fun tap(at: Point) = finger(at) { rest(40) }

  suspend fun doubleTap(at: Point) {
    tap(at)
    rest(80)
    tap(at)
  }

  suspend fun drag(from: Point, to: Point, ms: Long) = finger(from) { follow(ms) { mix(from, to, it) } }

  suspend fun longPressDrag(from: Point, to: Point, ms: Long) = finger(from) {
    rest(longPressMs + 150)
    follow(ms) { mix(from, to, it) }
  }

  suspend fun flingUp() = drag(screen.at(.4f, .75f), screen.at(.4f, .25f), 110)

  suspend fun flingDown() = drag(screen.at(.4f, .3f), screen.at(.4f, .75f), 110)

  /** [n] up and one back, each left to run out. */
  suspend fun flings(n: Int) {
    repeat(n) {
      flingUp()
      rest(700)
    }
    flingDown()
    rest(700)
  }

  /** Two fingers above each other around the centre, [from] pixels apart to [to]. */
  suspend fun pinch(from: Float, to: Float, ms: Long) {
    val centre = screen.at(.5f, .5f)
    fun pair(span: Float) = listOf(Point(centre.x, centre.y - span / 2), Point(centre.x, centre.y + span / 2))
    var last = pair(from)
    guarded({ last }) {
      touch(Touch(TouchAction.Down, last.take(1)))
      touch(Touch(TouchAction.PointerDown, last))
      over(ms) {
        last = pair(from + (to - from) * it)
        touch(Touch(TouchAction.Move, last))
      }
      touch(Touch(TouchAction.PointerUp, last))
      touch(Touch(TouchAction.Up, last.take(1)))
    }
    rest(900)
  }

  /** Scrolls a little so the handle shows, takes it, and follows [path]. */
  suspend fun scrub(handle: ScrubHandle, ms: Long, path: (Float) -> Float) {
    drag(screen.at(.4f, .6f), screen.at(.4f, .45f), 200)
    rest(300)
    val start = Point(handle.x, handle.y)
    val top = handle.top
    val bottom = handle.bottom
    finger(start) {
      follow(ms) {
        val want = top + (bottom - top) * path(it)
        Point(start.x, if (it < JOIN) start.y + (want - start.y) * it / JOIN else want)
      }
    }
  }

  /** Predictive back from the left edge, as the system reports it to the app. */
  suspend fun back(commit: Boolean, ms: Long) {
    val from = screen.at(0f, .5f)
    val to = screen.at(.5f, .5f)
    var ended = false
    back(Back.Started(from))
    try {
      over(ms) { back(Back.Progressed(mix(from, to, it), it)) }
      ended = true
      back(if (commit) Back.Committed else Back.Cancelled)
    } finally {
      if (!ended) back(Back.Cancelled)
    }
  }

  private var held = Point(0f, 0f)

  private suspend fun finger(at: Point, body: suspend () -> Unit) {
    held = at
    guarded({ listOf(held) }) {
      touch(Touch(TouchAction.Down, listOf(at)))
      body()
      touch(Touch(TouchAction.Up, listOf(held)))
    }
  }

  private suspend fun follow(ms: Long, at: (Float) -> Point) = over(ms) {
    held = at(it)
    touch(Touch(TouchAction.Move, listOf(held)))
  }

  /** A gesture that does not finish is cancelled: the next scene must not start with a finger down. */
  private suspend fun guarded(points: () -> List<Point>, body: suspend () -> Unit) {
    var done = false
    try {
      body()
      done = true
    } finally {
      if (!done) touch(Touch(TouchAction.Cancel, points()))
    }
  }

  private suspend fun over(ms: Long, step: (Float) -> Unit) {
    val t0 = clock.now
    while (true) {
      val f = (clock.frame() - t0) / ms.toFloat()
      if (f >= 1f) break
      step(f)
    }
    step(1f)
  }

  private fun mix(a: Point, b: Point, f: Float) = Point(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)

  private companion object {
    /** The part of a scrub spent leaving the handle for the path. */
    const val JOIN = .06f
  }
}
