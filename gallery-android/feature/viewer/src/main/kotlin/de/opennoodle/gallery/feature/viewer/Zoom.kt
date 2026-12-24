package de.opennoodle.gallery.feature.viewer

import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * Zooming one photo of [fitWidth] × [fitHeight] when it fits a screen of [width] × [height]: by how much, and how far it may move.
 * A pan is the photo's centre from the screen's, in pixels. Pure, so that it can be tested without fingers.
 */
class ZoomBox(val width: Float, val height: Float, val fitWidth: Float, val fitHeight: Float) {
  private fun roomX(scale: Float) = max(0f, (fitWidth * scale - width) / 2)
  private fun roomY(scale: Float) = max(0f, (fitHeight * scale - height) / 2)

  fun boundX(x: Float, scale: Float): Float = roomX(scale).let { x.coerceIn(-it, it) }
  fun boundY(y: Float, scale: Float): Float = roomY(scale).let { y.coerceIn(-it, it) }

  /** Moved by [by] from [from]: past the edge it follows at a third. */
  fun rubberX(from: Float, by: Float, scale: Float): Float = rubber(from, by, roomX(scale))
  fun rubberY(from: Float, by: Float, scale: Float): Float = rubber(from, by, roomY(scale))

  private fun rubber(from: Float, by: Float, room: Float): Float {
    val to = from + by
    if (to in -room..room) return to
    // The part that is still inside moves as far as the finger, the rest a third of it.
    val edge = to.coerceIn(-room, room)
    val inside = if (from in -room..room) edge - from else 0f
    return from + inside + (by - inside) * RUBBER
  }

  /**
   * Zoomed by two fingers from scale [s0] to [s1] around the [spot] between them, from the screen's middle, and moved [by] with them. It
   * stays within its edges, and so in the middle while it is smaller than the screen; already past an edge, it goes no further.
   */
  fun pinchedX(from: Float, spot: Float, by: Float, s0: Float, s1: Float): Float = pinched(from, spot, by, s1 / s0, roomX(s0), roomX(s1))
  fun pinchedY(from: Float, spot: Float, by: Float, s0: Float, s1: Float): Float = pinched(from, spot, by, s1 / s0, roomY(s0), roomY(s1))

  private fun pinched(from: Float, spot: Float, by: Float, factor: Float, room: Float, roomNow: Float): Float {
    // What it is past one edge gives it nothing at the other.
    val low = -roomNow - max(0f, -from - room)
    val high = roomNow + max(0f, from - room)
    return ((from - spot) * factor + spot + by).coerceIn(low, high)
  }

  /** What fills the screen: the photo's larger scale to cover it. */
  val fill: Float get() = if (fitWidth <= 0f || fitHeight <= 0f) 1f else max(width / fitWidth, height / fitHeight)

  /** Scale, pan x and y after a double tap at ([x], [y]) on a photo at [scale]: in, around the spot, or back. */
  fun doubleTap(scale: Float, x: Float, y: Float): Triple<Float, Float, Float> {
    if (scale > 1.05f) return Triple(1f, 0f, 0f)
    val to = max(DOUBLE_TAP, fill).coerceAtMost(MAX_SCALE)
    return Triple(to, boundX((width / 2 - x) * (to - 1), to), boundY((height / 2 - y) * (to - 1), to))
  }

  /** [scale] changed by a pinch's [factor]: beyond the largest and below the smallest it resists. */
  fun pinched(scale: Float, factor: Float): Float {
    val raw = scale * factor
    return when {
      raw > MAX_SCALE -> (scale * (1 + (factor - 1) * RESIST)).coerceIn(min(scale, MAX_SCALE), MAX_SCALE * OVER)
      raw < 1f -> (scale * (1 + (factor - 1) * RESIST)).coerceIn(UNDER, max(scale, 1f))
      else -> raw
    }
  }

  /** Where a scale let go settles. */
  fun settled(scale: Float): Float = scale.coerceIn(1f, MAX_SCALE)

  companion object {
    /** `asset_page.widget.dart`: 12. */
    const val MAX_SCALE = 12f
    const val DOUBLE_TAP = 2.5f
    private const val RUBBER = 1f / 3
    private const val RESIST = .35f
    private const val OVER = 1.4f
    private const val UNDER = .7f
  }
}

/** A photo of [width] × [height] as large as fits a box: the middle of it, of its own shape. Unknown sizes are a square. */
fun fitRect(width: Int?, height: Int?, boxWidth: Float, boxHeight: Float, out: RectF) {
  val ratio = if (width != null && height != null && width > 0 && height > 0) width.toFloat() / height else 1f
  val w = min(boxWidth, boxHeight * ratio)
  val h = w / ratio
  out.set((boxWidth - w) / 2, (boxHeight - h) / 2, (boxWidth + w) / 2, (boxHeight + h) / 2)
}

/**
 * Where a flying photo is at [progress]: 0 its cell, 1 its place on the screen, in between both. Past 1 it stays in its place:
 * grown beyond it and back, it looked like a flicker; below 0, landing in the cell, it dips by at most a third of the cell and shrinks by at most a quarter, so that it never
 * goes further than the cell's own size (`flight`). No cell: it grows from 90% where it is.
 */
fun flightRect(cell: RectF?, full: RectF, progress: Float, out: RectF) {
  if (cell == null) {
    val z = NO_CELL + (1 - NO_CELL) * progress.coerceIn(0f, 1f)
    val hw = full.width() / 2 * z
    val hh = full.height() / 2 * z
    out.set(full.centerX() - hw, full.centerY() - hh, full.centerX() + hw, full.centerY() + hh)
    return
  }
  if (progress >= 0f) {
    val p = progress.coerceAtMost(1f)
    out.set(mix(cell.left, full.left, p), mix(cell.top, full.top, p), mix(cell.right, full.right, p), mix(cell.bottom, full.bottom, p))
    return
  }
  val dipX = cell.width() * DIP
  val dipY = cell.height() * DIP
  val x = cell.centerX() + ((full.centerX() - cell.centerX()) * progress).coerceIn(-dipX, dipX)
  val y = cell.centerY() + ((full.centerY() - cell.centerY()) * progress).coerceIn(-dipY, dipY)
  val z = (1f + progress * SHRINK).coerceIn(SMALLEST, 1f) / 2
  out.set(x - cell.width() * z, y - cell.height() * z, x + cell.width() * z, y + cell.height() * z)
}

internal fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

private const val NO_CELL = .9f
private const val DIP = .33f
private const val SHRINK = 2.4f
private const val SMALLEST = .75f
