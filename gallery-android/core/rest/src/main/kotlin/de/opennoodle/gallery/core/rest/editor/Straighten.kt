package de.opennoodle.gallery.core.rest.editor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Straightening by a few degrees (`web/src/lib/gallery/edit/straighten.ts`). */
object Straighten {
  /**
   * How far a photo is enlarged when it is turned, so that it still fills its own frame (`straighten_factors` in
   * `native/crates/native_core/src/gallery.rs`, which draws the saved photo).
   */
  fun zoom(width: Double, height: Double, degrees: Double): Double {
    val angle = degrees * PI / 180
    return cos(angle) + max(width / height, height / width) * abs(sin(angle))
  }

  /** Less than this is not worth softening the photo for. */
  const val STRAIGHT = 0.4

  /** The longest side of the sample [find] looks at, as on the web. */
  const val SAMPLE = 320

  /** Auto looks no further than this: what leans more is meant to, or needs a hand on the slider. */
  private const val WIDEST = 15
  private const val BINS = 720

  /** How much better than usual the lines have to agree before they count as a horizon or a wall. */
  private const val CLEAR = 1.3

  private class Edge(val x: Double, val y: Double, val weight: Double, val isFlat: Boolean)

  /** The edges that are nearly level or nearly upright: horizons, walls, door frames. */
  private fun edges(pixels: IntArray, width: Int, height: Int): List<Edge> {
    val light = FloatArray(width * height) {
      val p = pixels[it]
      (0.2126 * (p ushr 16 and 0xff) + 0.7152 * (p ushr 8 and 0xff) + 0.0722 * (p and 0xff)).toFloat()
    }
    val out = ArrayList<Edge>()
    for (y in 2 until height - 2) {
      for (x in 2 until width - 2) {
        val i = y * width + x
        val above = i - width
        val below = i + width
        fun at(place: Int) = light[place].toDouble()
        val across = 2 * (at(i + 1) - at(i - 1)) + at(below + 1) - at(below - 1) + at(above + 1) - at(above - 1)
        val down = 2 * (at(below) - at(above)) + at(below + 1) - at(above + 1) + at(below - 1) - at(above - 1)
        val strength = hypot(across, down)
        val isFlat = abs(down) > 2.5 * abs(across)
        if (strength > 24 && (isFlat || abs(across) > 2.5 * abs(down))) out += Edge(x - width / 2.0, y - height / 2.0, min(strength, 160.0), isFlat)
      }
    }
    return out
  }

  /** How well the edges line up along rows and columns once the photo is turned: high when a line falls into one row. */
  private fun agreement(edges: List<Edge>, degrees: Double): Double {
    val angle = degrees * PI / 180
    val c = cos(angle)
    val s = sin(angle)
    val rows = FloatArray(BINS + 1)
    val columns = FloatArray(BINS + 1)
    for (e in edges) {
      val place = BINS / 2 + (if (e.isFlat) e.y * c + e.x * s else e.x * c - e.y * s) * 1.4
      val bin = floor(place).toInt()
      if (bin !in 0 until BINS) continue
      val target = if (e.isFlat) rows else columns
      target[bin] = (target[bin] + e.weight * (1 - (place - bin))).toFloat()
      target[bin + 1] = (target[bin + 1] + e.weight * (place - bin)).toFloat()
    }
    var sum = 0.0
    for (i in 0 until BINS) sum += rows[i].toDouble() * rows[i] + columns[i].toDouble() * columns[i]
    return sum
  }

  /**
   * The degrees that make a photo's horizon or walls straight, or null when nothing in it says which way is up. [pixels] are of a
   * picture [SAMPLE] long.
   */
  fun find(pixels: IntArray, width: Int, height: Int): Double? {
    val edges = edges(pixels, width, height)
    val tried = List(WIDEST * 4 + 1) { (it / 2.0 - WIDEST).let { degrees -> degrees to agreement(edges, degrees) } }
    var best = tried.first()
    for (each in tried) if (each.second > best.second) best = each
    val usual = tried.map { it.second }.sorted()[tried.size / 2]
    val middle = best.first
    for (step in -4..4) {
      val degrees = middle + step / 10.0
      val score = agreement(edges, degrees)
      if (score > best.second) best = degrees to score
    }
    return if (usual > 0 && best.second / usual >= CLEAR) webRound(best.first * 10) / 10 else null
  }
}
