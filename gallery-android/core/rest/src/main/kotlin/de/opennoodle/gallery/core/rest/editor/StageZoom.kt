package de.opennoodle.gallery.core.rest.editor

/**
 * How far the photo is zoomed in the editor, and where to (`StageZoom` of the iOS app). The photo as it fits lies in the middle of the
 * stage; places are measured from there. [photoWidth] and [photoHeight] are of the photo as it fits.
 */
data class StageZoom(val scale: Double = 1.0, val x: Double = 0.0, val y: Double = 0.0) {
  data class Sides(val photoWidth: Double, val photoHeight: Double, val stageWidth: Double, val stageHeight: Double)

  val isZoomed: Boolean get() = scale > 1

  /** Two fingers moved apart by [factor] around a place, which stays under them. */
  fun pinched(factor: Double, atX: Double, atY: Double, sides: Sides): StageZoom {
    val to = (scale * factor).coerceIn(1.0, MOST)
    val by = to / scale
    return StageZoom(to, atX - (atX - x) * by, atY - (atY - y) * by).kept(sides)
  }

  fun moved(dx: Double, dy: Double, sides: Sides): StageZoom = copy(x = x + dx, y = y + dy).kept(sides)

  /** The photo never leaves an edge of the stage that it could fill, and stays in the middle where it cannot. */
  fun kept(sides: Sides): StageZoom {
    val right = ((sides.photoWidth * scale - sides.stageWidth) / 2).coerceAtLeast(0.0)
    val down = ((sides.photoHeight * scale - sides.stageHeight) / 2).coerceAtLeast(0.0)
    return copy(x = x.coerceIn(-right, right), y = y.coerceIn(-down, down))
  }

  companion object {
    const val MOST = 4.0
  }
}
