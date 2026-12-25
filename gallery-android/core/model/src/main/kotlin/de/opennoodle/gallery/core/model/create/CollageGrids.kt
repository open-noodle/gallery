package de.opennoodle.gallery.core.model.create

import kotlin.math.abs
import kotlin.math.max

enum class CollageAxis(val id: String) { X("x"), Y("y") }

/**
 * A line between the photos of a grid, the same as the web's `getLines`. Moving it moves every edge on it. A line with a photo across it
 * in the middle comes in several stretches. [at] is where it is, [start] where it was made, [min] and [max] how far it can go, in parts of
 * the room; [length] is the room it moves over, in units of the page, and [box] the stretch of it with photos on both sides, on the page.
 */
data class CollageLine(
  val id: String,
  val axis: CollageAxis,
  val at: Double,
  val start: Double,
  val min: Double,
  val max: Double,
  val length: Double,
  val box: CollageBox,
) {
  /** Whether another line goes through its middle, where the handles of both would be. */
  fun isCrossed(lines: List<CollageLine>): Boolean {
    val x = box.x + box.width / 2
    val y = box.y + box.height / 2
    return lines.any { other ->
      when {
        other.axis == axis -> false
        axis == CollageAxis.X -> abs(other.box.y - y) < 60 && x in other.box.x..other.box.x + other.box.width
        else -> abs(other.box.x - x) < 60 && y in other.box.y..other.box.y + other.box.height
      }
    }
  }
}

/** How a page is cut for the three grids, by number of photos: x, y, width and height in parts of the page. */
internal object CollageGrids {
  private const val third = 1.0 / 3

  private fun part(x: Double, y: Double, width: Double, height: Double) = CollageBox(x, y, width, height)

  val parts: Map<Int, List<List<CollageBox>>> = mapOf(
    2 to listOf(
      listOf(part(0.0, 0.0, 0.5, 1.0), part(0.5, 0.0, 0.5, 1.0)),
      listOf(part(0.0, 0.0, 1.0, 0.5), part(0.0, 0.5, 1.0, 0.5)),
      listOf(part(0.0, 0.0, 1.0, 0.66), part(0.0, 0.66, 1.0, 0.34)),
    ),
    3 to listOf(
      listOf(part(0.0, 0.0, 1.0, 0.6), part(0.0, 0.6, 0.5, 0.4), part(0.5, 0.6, 0.5, 0.4)),
      listOf(part(0.0, 0.0, 0.62, 1.0), part(0.62, 0.0, 0.38, 0.5), part(0.62, 0.5, 0.38, 0.5)),
      listOf(part(0.0, 0.0, 1.0, third), part(0.0, third, 1.0, third), part(0.0, 2 * third, 1.0, third)),
    ),
    4 to listOf(
      listOf(part(0.0, 0.0, 0.5, 0.5), part(0.5, 0.0, 0.5, 0.5), part(0.0, 0.5, 0.5, 0.5), part(0.5, 0.5, 0.5, 0.5)),
      listOf(part(0.0, 0.0, 1.0, 0.56), part(0.0, 0.56, third, 0.44), part(third, 0.56, third, 0.44), part(2 * third, 0.56, third, 0.44)),
      listOf(part(0.0, 0.0, 0.6, 0.6), part(0.6, 0.0, 0.4, 0.4), part(0.6, 0.4, 0.4, 0.6), part(0.0, 0.6, 0.6, 0.4)),
    ),
    5 to listOf(
      listOf(part(0.0, 0.0, 0.5, 0.55), part(0.5, 0.0, 0.5, 0.55), part(0.0, 0.55, third, 0.45), part(third, 0.55, third, 0.45), part(2 * third, 0.55, third, 0.45)),
      listOf(part(0.0, 0.0, 0.64, 0.5), part(0.0, 0.5, 0.64, 0.5), part(0.64, 0.0, 0.36, third), part(0.64, third, 0.36, third), part(0.64, 2 * third, 0.36, third)),
      listOf(part(0.0, 0.0, 1.0, 0.4), part(0.0, 0.4, 0.5, 0.3), part(0.5, 0.4, 0.5, 0.3), part(0.0, 0.7, 0.5, 0.3), part(0.5, 0.7, 0.5, 0.3)),
    ),
    6 to listOf(
      listOf(part(0.0, 0.0, 0.5, third), part(0.5, 0.0, 0.5, third), part(0.0, third, 0.5, third), part(0.5, third, 0.5, third), part(0.0, 2 * third, 0.5, third), part(0.5, 2 * third, 0.5, third)),
      listOf(part(0.0, 0.0, 2 * third, 2 * third), part(2 * third, 0.0, third, third), part(2 * third, third, third, third), part(0.0, 2 * third, third, third), part(third, 2 * third, third, third), part(2 * third, 2 * third, third, third)),
      listOf(part(0.0, 0.0, third, 0.42), part(third, 0.0, third, 0.58), part(2 * third, 0.0, third, 0.42), part(0.0, 0.42, third, 0.58), part(third, 0.58, third, 0.42), part(2 * third, 0.42, third, 0.58)),
    ),
  )

  private fun lineId(axis: CollageAxis, at: Double) = "${axis.id}${Math.round(at * 100)}"

  private fun cut(axis: CollageAxis, at: Double, cuts: Map<String, Double>) = cuts[lineId(axis, at)] ?: at

  /** The parts of a grid after its lines were moved. */
  fun moved(parts: List<CollageBox>, cuts: Map<String, Double>): List<CollageBox> = if (cuts.isEmpty()) {
    parts
  } else {
    parts.map {
      val left = cut(CollageAxis.X, it.x, cuts)
      val top = cut(CollageAxis.Y, it.y, cuts)
      part(left, top, cut(CollageAxis.X, it.x + it.width, cuts) - left, cut(CollageAxis.Y, it.y + it.height, cuts) - top)
    }
  }

  /** A photo keeps at least this part of the room. */
  private const val MIN_PART = 0.15

  private class Stretch(val from: Double, val to: Double)

  private fun CollageBox.along(axis: CollageAxis) = if (axis == CollageAxis.X) Stretch(x, x + width) else Stretch(y, y + height)

  /** Joins what touches. */
  private fun joined(stretches: List<Stretch>): List<Stretch> = stretches.sortedBy { it.from }.fold(emptyList<Stretch>()) { done, next ->
    val last = done.lastOrNull()
    if (last != null && next.from <= last.to + 1e-6) done.dropLast(1) + Stretch(last.from, max(last.to, next.to)) else done + next
  }

  fun lines(index: Int, count: Int, page: CollagePage): List<CollageLine> {
    val parts = parts.getValue(count)[index]
    val now = moved(parts, page.cuts)
    val gap = page.gap
    val room = page.room
    val down = if (page.titlePlace == CollageTitlePlace.Above) page.titleBand else 0.0
    fun place(part: Double, size: Double) = gap / 2 + part * (size - gap)
    return CollageAxis.entries.flatMap { axis ->
      val across = if (axis == CollageAxis.X) CollageAxis.Y else CollageAxis.X
      parts.map { it.along(axis).from }.filter { it > 0 }.distinct().flatMap { start ->
        val id = lineId(axis, start)
        val before = now.filterIndexed { photo, _ -> lineId(axis, parts[photo].along(axis).to) == id }
        val after = now.filterIndexed { photo, _ -> lineId(axis, parts[photo].along(axis).from) == id }
        val at = cut(axis, start, page.cuts)
        val low = (before.maxOfOrNull { it.along(axis).from } ?: 0.0) + MIN_PART
        val high = (after.minOfOrNull { it.along(axis).to } ?: 1.0) - MIN_PART
        joined(after.map { it.along(across) }).map { stretch ->
          val long = stretch.to - stretch.from
          val box = if (axis == CollageAxis.X) {
            CollageBox(place(at, room.width), down + place(stretch.from, room.height), 0.0, long * (room.height - gap))
          } else {
            CollageBox(place(stretch.from, room.width), down + place(at, room.height), long * (room.width - gap), 0.0)
          }
          CollageLine(id, axis, at, start, low, high, (if (axis == CollageAxis.X) room.width else room.height) - gap, box)
        }
      }
    }
  }
}
