package de.opennoodle.gallery.core.model.create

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
}
