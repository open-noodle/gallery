package de.opennoodle.gallery.core.rest.editor

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A magnifier: its middle as parts of the untouched photo, and its radius as part of the photo's long edge. */
data class Loupe(val x: Double, val y: Double, val radius: Double) {
  companion object {
    /** How much larger it shows what is under it. */
    private const val ZOOM = 2.0

    /** Null for a mark that is none. [width] and [height] are the photo's shape. */
    fun of(mark: MarkupMark, width: Double, height: Double): Loupe? {
      if (mark.kind != MarkupKind.Magnifier || mark.points.size < 4) return null
      val p = mark.points
      return Loupe(p[0], p[1], hypot((p[2] - p[0]) * width, (p[3] - p[1]) * height) / max(width, height))
    }

    fun of(marks: List<MarkupMark>, width: Double, height: Double): List<Loupe> = marks.mapNotNull { of(it, width, height) }

    /**
     * Magnifies parts of ARGB [pixels], straightened and coloured, in place: `magnify` in `native/crates/native_core/src/markup.rs`,
     * which draws the saved photo, and `web/src/lib/gallery/edit/magnify.ts`. The shared fixture has the server's own pictures.
     */
    fun magnify(pixels: IntArray, width: Int, height: Int, loupes: List<Loupe>, degrees: Double) {
      val view = MarkupView(width.toDouble(), height.toDouble(), degrees)
      for (loupe in loupes) {
        val middle = view.toFrame(MarkupPoint(loupe.x, loupe.y))
        val radius = loupe.radius * view.unit * 1000
        val top = floor(middle.y - radius).coerceIn(0.0, height.toDouble()).toInt()
        val bottom = ceil(middle.y + radius).coerceIn(0.0, height.toDouble()).toInt()
        val left = floor(middle.x - radius).coerceIn(0.0, width.toDouble()).toInt()
        val right = ceil(middle.x + radius).coerceIn(0.0, width.toDouble()).toInt()
        if (top >= bottom || left >= right) continue
        // What it shows lies within it; only that is copied, as it is drawn over.
        val first = max(top - 1, 0)
        val from = max(left - 1, 0)
        val across = min(right + 1, width) - from
        val before = IntArray((min(bottom + 1, height) - first) * across)
        for (row in 0 until before.size / across) pixels.copyInto(before, row * across, (first + row) * width + from, (first + row) * width + from + across)
        fun at(x: Int, y: Int) = before[(y.coerceIn(0, height - 1) - first) * across + x.coerceIn(0, width - 1) - from]
        for (row in top until bottom) for (column in left until right) {
          val dx = column + 0.5 - middle.x
          val dy = row + 0.5 - middle.y
          if (dx * dx + dy * dy >= radius * radius) continue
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
          val i = row * width + column
          pixels[i] = pixels[i] and (255 shl 24) or band(16) or band(8) or band(0)
        }
      }
    }
  }
}
