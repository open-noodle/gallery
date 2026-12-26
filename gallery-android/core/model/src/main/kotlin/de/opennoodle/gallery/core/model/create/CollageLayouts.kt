package de.opennoodle.gallery.core.model.create

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Layouts beyond the grids, the same as the web's `collage-layouts.ts`. Each fills a room of the page's units and keeps half a gap inside
 * its edges and around every photo, so the space between two photos is the space around the page.
 */
internal object CollageLayouts {
  /** The room without the half gap around it. */
  private fun inner(room: CollageSize, gap: Double) = CollageBox(gap / 2, gap / 2, room.width - gap, room.height - gap)

  private fun inset(box: CollageBox, gap: Double) = CollageFrame(CollageBox(box.x + gap / 2, box.y + gap / 2, box.width - gap, box.height - gap))

  private fun boundsOf(points: List<CollagePoint>): CollageBox {
    val left = points.minOf { it.x }
    val top = points.minOf { it.y }
    return CollageBox(left, top, points.maxOf { it.x } - left, points.maxOf { it.y } - top)
  }

  private const val SLOPE = 0.16

  /** Photos beside each other on a wide page and under each other on a high one, cut apart by leaning lines. */
  fun slanted(count: Int, room: CollageSize, gap: Double): List<CollageFrame> {
    val box = inner(room, gap)
    val isHigh = box.height > box.width
    val length = if (isHigh) box.height else box.width
    val second = (count + 1) / 2
    val bands = if (count < 4) listOf(count) else listOf(count - second, second)
    val depth = (if (isHigh) box.width else box.height) / bands.size
    return bands.flatMapIndexed { band, inBand ->
      val step = length / inBand
      // The next band leans the other way.
      val lean = min(SLOPE * depth / 2, step * 0.2) * (if (band % 2 == 1) -1 else 1)
      val beside = gap / 2 * hypot(1.0, 2 * lean / depth)
      val near = band * depth + gap / 2
      val far = (band + 1) * depth - gap / 2
      // Where a line that crosses the middle of the band at [middle] is, that far across.
      fun at(middle: Double, across: Double) = middle + lean * (1 - 2 * (across - band * depth) / depth)
      List(inBand) { index ->
        fun start(across: Double) = if (index == 0) gap / 2 else at(index * step, across) + beside
        fun end(across: Double) = if (index == inBand - 1) length - gap / 2 else at((index + 1) * step, across) - beside
        val outline = listOf(start(near) to near, end(near) to near, end(far) to far, start(far) to far).map { (along, across) ->
          if (isHigh) CollagePoint(box.x + across, box.y + along) else CollagePoint(box.x + along, box.y + across)
        }
        CollageFrame(boundsOf(outline), isSquare = true, outline = outline)
      }
    }
  }

  /** A round photo over the others: in their middle, or in a corner when there is only one other. */
  fun centerpiece(others: List<CollageFrame>, room: CollageSize, gap: Double): List<CollageFrame> {
    val side = min(room.width, room.height) * 0.46
    val place = if (others.size > 1) CollagePoint(0.5, 0.5) else CollagePoint(0.9, 0.92)
    val box = CollageBox((room.width - side) * place.x, (room.height - side) * place.y, side, side)
    return others + CollageFrame(box, isRound = true, rim = max(10.0, gap))
  }

  /** Columns that start at different heights. */
  fun steps(count: Int, room: CollageSize, gap: Double): List<CollageFrame> {
    val box = inner(room, gap)
    val columns = if (box.width > box.height) min(count, 3) else if (count < 5) 2 else 3
    val drop = box.height * 0.1
    val width = box.width / columns
    return List(columns) { it }.flatMap { column ->
      val inColumn = (count - column + columns - 1) / columns
      val height = (box.height - drop) / inColumn
      List(inColumn) { row -> inset(CollageBox(box.x + column * width, box.y + (if (column % 2 == 1) drop else 0.0) + row * height, width, height), gap) }
    }
  }

  /** One large photo, with the others in a strip under it, or beside it on a wide page where they fit. */
  fun bigAndStrip(count: Int, room: CollageSize, gap: Double): List<CollageFrame> {
    val box = inner(room, gap)
    val isWide = box.width > box.height && count < 5
    val big = if (isWide) 0.7 else 0.74
    val small = 1.0 / (count - 1)
    val parts = listOf(CollageBox(0.0, 0.0, 1.0, big)) + List(count - 1) { CollageBox(it * small, big, small, 1 - big) }
    return parts.map {
      val part = if (isWide) CollageBox(it.y, it.x, it.height, it.width) else it
      inset(CollageBox(box.x + part.x * box.width, box.y + part.y * box.height, part.width * box.width, part.height * box.height), gap)
    }
  }

  private class Circle(val x: Double, val y: Double, val radius: Double)

  /** By number of photos, on a page 1 wide and 1.16 high. */
  private val circles = mapOf(
    2 to listOf(Circle(0.33, 0.36, 0.31), Circle(0.71, 0.86, 0.27)),
    3 to listOf(Circle(0.31, 0.32, 0.29), Circle(0.76, 0.64, 0.22), Circle(0.31, 0.88, 0.25)),
    4 to listOf(Circle(0.29, 0.31, 0.27), Circle(0.77, 0.27, 0.2), Circle(0.23, 0.82, 0.2), Circle(0.71, 0.81, 0.27)),
    5 to listOf(Circle(0.27, 0.28, 0.25), Circle(0.76, 0.24, 0.21), Circle(0.62, 0.62, 0.17), Circle(0.23, 0.79, 0.21), Circle(0.73, 0.97, 0.17)),
    6 to listOf(
      Circle(0.25, 0.25, 0.23), Circle(0.7, 0.21, 0.18), Circle(0.79, 0.61, 0.19), Circle(0.36, 0.67, 0.18), Circle(0.18, 1.0, 0.14), Circle(0.68, 0.97, 0.17),
    ),
  )

  /** Circles of different sizes. */
  fun bubbles(count: Int, room: CollageSize, gap: Double): List<CollageFrame> {
    val isWide = room.width > room.height
    val width = if (isWide) room.height else room.width
    val height = if (isWide) room.width else room.height
    val scale = min(width, height / 1.16)
    return circles.getValue(count).map {
      val radius = scale * it.radius
      // Longer pages spread them out, each as far from the edges as before in proportion.
      val x = radius + (it.x - it.radius) / (1 - 2 * it.radius) * (width - 2 * radius)
      val y = radius + (it.y - it.radius) / (1.16 - 2 * it.radius) * (height - 2 * radius)
      val half = radius - gap / 2
      CollageFrame(CollageBox((if (isWide) y else x) - half, (if (isWide) x else y) - half, 2 * half, 2 * half), isRound = true)
    }
  }
}
