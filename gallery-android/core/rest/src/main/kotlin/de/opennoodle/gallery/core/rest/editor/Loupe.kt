package de.opennoodle.gallery.core.rest.editor

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** A magnifier: its middle as parts of the untouched photo, and its radius as part of the photo's long edge. */
data class Loupe(val x: Double, val y: Double, val radius: Double) {
  companion object {
    /** How much larger it shows what is under it. */
    const val ZOOM = 2.0

    /** Null for a mark that is none. [width] and [height] are the photo's shape. */
    fun of(mark: MarkupMark, width: Double, height: Double): Loupe? {
      if (mark.kind != MarkupKind.Magnifier || mark.points.size < 4) return null
      val p = mark.points
      return Loupe(p[0], p[1], hypot((p[2] - p[0]) * width, (p[3] - p[1]) * height) / max(width, height))
    }

    fun of(marks: List<MarkupMark>, width: Double, height: Double): List<Loupe> = marks.mapNotNull { of(it, width, height) }

    /** Magnifies parts of ARGB [pixels], straightened and coloured, in place. */
    fun magnify(pixels: IntArray, width: Int, height: Int, loupes: List<Loupe>, degrees: Double) {
      val view = MarkupView(width.toDouble(), height.toDouble(), degrees)
      for (loupe in loupes) {
        val part = loupe.part(view) ?: continue
        val from = IntArray(part.width * part.height)
        for (row in 0 until part.height) {
          val start = (part.top + row) * width + part.left
          pixels.copyInto(from, row * part.width, start, start + part.width)
        }
        val made = loupe.magnified(from, part, view)
        for (row in 0 until part.height) made.copyInto(pixels, (part.top + row) * width + part.left, row * part.width, (row + 1) * part.width)
      }
    }
  }

  /** Pixels of a photo: [width] by [height] of them, from ([left], [top]) on. */
  data class Part(val left: Int, val top: Int, val width: Int, val height: Int)

  fun middle(view: MarkupView) = view.toFrame(MarkupPoint(x, y))

  /** Its radius in [view]. */
  fun reach(view: MarkupView) = radius * view.unit * 1000

  /** What it covers of a photo as large as [view], and a pixel around it; null beside the photo. */
  fun part(view: MarkupView): Part? {
    val middle = middle(view)
    val reach = reach(view)
    val left = (floor(middle.x - reach) - 1).coerceIn(0.0, view.width).toInt()
    val top = (floor(middle.y - reach) - 1).coerceIn(0.0, view.height).toInt()
    val right = (ceil(middle.x + reach) + 1).coerceIn(0.0, view.width).toInt()
    val bottom = (ceil(middle.y + reach) + 1).coerceIn(0.0, view.height).toInt()
    return Part(left, top, right - left, bottom - top).takeIf { it.width > 0 && it.height > 0 }
  }

  /**
   * The ARGB pixels of [part] magnified: `magnify` in `native/crates/native_core/src/markup.rs`, which draws the saved photo, and
   * `web/src/lib/gallery/edit/magnify.ts`. The shared fixture has the server's own pictures.
   */
  fun magnified(from: IntArray, part: Part, view: MarkupView): IntArray {
    val made = from.copyOf()
    val middle = middle(view)
    val reach = reach(view)
    // What it shows lies between its middle and the place that shows it, so within the part.
    fun at(x: Int, y: Int) = from[(y - part.top).coerceIn(0, part.height - 1) * part.width + (x - part.left).coerceIn(0, part.width - 1)]
    for (row in 0 until part.height) for (column in 0 until part.width) {
      val dx = part.left + column + 0.5 - middle.x
      val dy = part.top + row + 0.5 - middle.y
      if (dx * dx + dy * dy >= reach * reach) continue
      val x = middle.x + dx / ZOOM - 0.5
      val y = middle.y + dy / ZOOM - 0.5
      val west = floor(x).toInt()
      val north = floor(y).toInt()
      val east = x - west
      val down = y - north
      val nw = at(west, north)
      val ne = at(west + 1, north)
      val sw = at(west, north + 1)
      val se = at(west + 1, north + 1)
      fun band(shift: Int): Int {
        fun part(p: Int) = (p ushr shift and 255).toDouble()
        val upper = part(nw) * (1 - east) + part(ne) * east
        val lower = part(sw) * (1 - east) + part(se) * east
        return (upper * (1 - down) + lower * down + 0.5).toInt() shl shift
      }
      val i = row * part.width + column
      made[i] = made[i] and (255 shl 24) or band(16) or band(8) or band(0)
    }
    return made
  }
}
