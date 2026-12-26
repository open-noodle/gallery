package de.opennoodle.gallery.core.rest.editor

import kotlin.math.hypot
import kotlin.math.max

/** A magnifier: its middle as parts of the untouched photo, and its radius as part of the photo's long edge. */
data class Loupe(val x: Double, val y: Double, val radius: Double) : PhotoPatch {
  companion object {
    /** How much larger it shows what is under it. */
    private const val ZOOM = 2.0

    /** Null for a mark that is none. [width] and [height] are the photo's shape. */
    fun of(mark: MarkupMark, width: Double, height: Double): Loupe? {
      if (mark.kind != MarkupKind.Magnifier || mark.points.size < 4) return null
      val p = mark.points
      return Loupe(p[0], p[1], hypot((p[2] - p[0]) * width, (p[3] - p[1]) * height) / max(width, height))
    }
  }

  private fun middle(view: MarkupView) = view.toFrame(MarkupPoint(x, y))

  private fun reach(view: MarkupView) = radius * view.unit * 1000

  override fun part(view: MarkupView): PhotoPart? = PhotoPart.around(middle(view), reach(view), view)

  /**
   * `magnify` in `native/crates/native_core/src/markup.rs`, which draws the saved photo, and `web/src/lib/gallery/edit/magnify.ts`. The
   * shared fixture has the server's own pictures. What it shows lies between its middle and the place that shows it, so within the part.
   */
  override fun made(from: IntArray, part: PhotoPart, view: MarkupView): IntArray {
    val made = from.copyOf()
    val middle = middle(view)
    val reach = reach(view)
    for (row in 0 until part.height) for (column in 0 until part.width) {
      val dx = part.left + column + 0.5 - middle.x
      val dy = part.top + row + 0.5 - middle.y
      if (dx * dx + dy * dy < reach * reach) made[row * part.width + column] = part.between(from, middle.x + dx / ZOOM, middle.y + dy / ZOOM)
    }
    return made
  }
}
