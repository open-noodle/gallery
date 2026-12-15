package de.opennoodle.gallery.core.model.grid

// Edit mode's geometry, moved from the Filters page's `SearchLayout.kt` (#1425): where each widget stands, the gap a lifted widget
// leaves, and autoscroll. Ported from the iOS build's `WidgetGridLayoutEditing.swift`.

/**
 * A page's grid: [columns] sharing [width], rows [cell] high with [gap] between, but for the rows whose height [rowHeights] gives (a
 * band's, as it measured itself). Rows past the list are [cell] high.
 */
data class GridGeometry(
  val width: Double, val columns: Int, val cell: Double, val gap: Double, val rowHeights: List<Double> = emptyList(),
  /** The page's own spacing of its rows and sides (the Collections page); null: the Filters page's uniform rows from the edge. */
  val spacing: GridSpacing? = null,
  /** With [spacing]: which of [rowHeights] are a band's. */
  val rowIsBand: List<Boolean> = emptyList(),
) {
  /** From one column, or one [cell]-high row, to the next. */
  val pitchX: Double get() = spacing?.let { (width - 2 * it.inset + gap) / columns } ?: ((width + gap) / columns)
  val pitchY: Double get() = cell + gap

  /** The same grid with the row heights [packed] makes: a band's row is [bandHeights]' height for it, every other row [cell]. */
  fun <ID : GridId> rows(packed: List<PackedGridItem<ID>>, bandHeights: Map<ID, Double>): GridGeometry {
    if (spacing == null && bandHeights.isEmpty()) return this
    val count = packed.maxOfOrNull { it.row + it.rows } ?: 0
    val heights = MutableList(count) { cell }
    val isBand = MutableList(count) { false }
    for (p in packed) if (p.isBand) {
      heights[p.row] = bandHeights[p.id] ?: cell
      isBand[p.row] = true
    }
    return copy(rowHeights = heights, rowIsBand = if (spacing == null) emptyList() else isBand)
  }

  /** Where each row of [rowHeights] starts. Without other heights than [cell], exactly row × (cell + gap). */
  val rowTops: List<Double> get() = rowHeights.indices.map(::top)

  /** Where [row] starts: row × (cell + gap), lower by what each taller row above it adds. */
  fun top(row: Int): Double = if (spacing == null) row * pitchY + taller(row) else spacedTops(row)[row]

  /** [GridSpacing]'s tops of the rows up to [row], those past the measured ones [cell] high and not bands. */
  private fun spacedTops(row: Int): List<Double> {
    val count = maxOf(row + 1, rowHeights.size)
    return (spacing ?: GridSpacing(cell, gap, gap)).tops(List(count) { height(it) }, List(count) { it < rowIsBand.size && rowIsBand[it] })
  }

  /** How tall [row] is: its measured height, else a cell's. */
  private fun height(row: Int): Double = if (row < rowHeights.size) rowHeights[row] else cell

  /** What the rows above [row] add to [cell] each. */
  private fun taller(row: Int): Double {
    var extra = 0.0
    for (r in 0 until minOf(row, rowHeights.size)) extra += rowHeights[r] - cell
    return extra
  }

  fun origin(p: PackedGridItem<*>): GridPoint {
    val s = spacing ?: return GridPoint(p.column * pitchX, top(p.row))
    return GridPoint(if (p.isBand) s.bandX else s.x(p.column, columns, width), top(p.row))
  }

  fun size(p: PackedGridItem<*>): GridPoint {
    val s = spacing ?: return GridPoint(p.columns * pitchX - gap, p.rows * pitchY - gap + (taller(p.row + p.rows) - taller(p.row)))
    // As the grid places it: from its first row's top to its last row's bottom.
    val last = p.row + p.rows - 1
    return GridPoint(if (p.isBand) s.bandWidth(width) else s.width(p.columns, columns, width), top(last) + height(last) - top(p.row))
  }

  fun centre(p: PackedGridItem<*>): GridPoint {
    val o = origin(p)
    val s = size(p)
    return GridPoint(o.x + s.x / 2, o.y + s.y / 2)
  }

  /**
   * For each index the lifted widget could be put back at among the others, where its centre would land. A band's row is as tall as
   * [bandHeights] says, wherever the order puts it.
   */
  fun <ID : GridId> landedCentres(entries: List<GridEntry<ID>>, lifted: Int, bandHeights: Map<ID, Double> = emptyMap()): List<GridPoint> =
    entries.indices.map { k ->
      val packed = WidgetGridLayout.pack(WidgetGridLayout.inserting(entries, lifted, k), columns)
      rows(packed, bandHeights).centre(packed[k])
    }
}

/**
 * Where the gap stands while a widget is lifted: at the index whose landed centre is nearest the lifted copy's centre, once that one is
 * [lead] nearer than the current one and has stayed nearest for [delay]. Times in any unit, the same as [delay]'s.
 */
class GapChooser(index: Int, private val lead: Double, private val delay: Double) {
  var index: Int = index
    private set
  private var pending: Int? = null
  private var since = 0.0

  /** [distances]: from the copy's centre to the landed centre at each index. True when the gap moved. */
  fun update(distances: List<Double>, now: Double): Boolean {
    if (index >= distances.size || distances.isEmpty()) return false
    val best = distances.indices.minBy { distances[it] }
    if (best == index || distances[best] + lead > distances[index]) {
      pending = null
      return false
    }
    if (pending != best) {
      pending = best
      since = now
      return false
    }
    if (now - since < delay - 1e-9) return false
    index = best
    pending = null
    return true
  }
}

object Autoscroll {
  /**
   * Speed while a finger holds a widget or a handle within [zone] of the scroll area's [top] or [bottom]: up to [most], scaled by how
   * deep it is in the zone; negative scrolls up. With Android's 60 dp and 600 dp/s that is min(600, depth × 10) dp/s.
   */
  fun speed(zone: Double, most: Double, finger: Double, top: Double, bottom: Double): Double = when {
    finger < top + zone -> -most * minOf(1.0, (top + zone - finger) / zone)
    finger > bottom - zone -> most * minOf(1.0, (finger - (bottom - zone)) / zone)
    else -> 0.0
  }
}

/**
 * Where a page that spaces its bands itself draws its rows and columns (the Collections page, #1425: its bands are today's shelves,
 * with the space above their titles). Rows are summed one by one, as a column of them places them: [bandGap] above a band, [lead]
 * above a row of cells that starts the grid or follows a band (a card brings no space of its own), and [gap] between rows of cells.
 * Cells stand [inset] in from each side; a band spans the whole width. Ported from the iOS build's `GridSpacing`.
 */
data class GridSpacing(val cell: Double, val gap: Double, val bandGap: Double, val lead: Double = 0.0, val inset: Double = 0.0) {
  /** Each row's top, from each row's height and whether it is a band's. */
  fun tops(heights: List<Double>, isBand: List<Boolean>): List<Double> {
    val tops = ArrayList<Double>(heights.size)
    var y = 0.0
    for ((r, height) in heights.withIndex()) {
      if (isBand.getOrElse(r) { false }) {
        y += if (r == 0) 0.0 else bandGap
      } else {
        val afterBand = r > 0 && isBand.getOrElse(r - 1) { false }
        y += if (r == 0 || afterBand) lead else gap
      }
      tops += y
      y += height
    }
    return tops
  }

  /** One column's width, of [count] across [width] less the inset on each side. */
  private fun pitch(count: Int, width: Double): Double = (width - 2 * inset - (count - 1) * gap) / count

  /** Where a cell at [column] starts, of [of] columns across [width]. */
  fun x(column: Int, of: Int, width: Double): Double = inset + column * (pitch(of, width) + gap)

  /** How wide a cell [columns] wide is, of [of] columns across [width]. */
  fun width(columns: Int, of: Int, width: Double): Double = columns * pitch(of, width) + (columns - 1) * gap

  /** A band: the whole width, from its edge. */
  fun bandWidth(width: Double): Double = width

  val bandX: Double get() = 0.0
}

/** How many columns a page of widgets has (the iOS build's `SearchLayout.columns`). */
object GridColumns {
  /**
   * Four on a phone, two at large text, where a column is twice as wide; on a wider screen as many steps of four (or two) as fit a
   * phone's column each, up to twelve.
   */
  fun columns(width: Double, gap: Double, isLargeText: Boolean): Int {
    val pitch = if (isLargeText) PHONE_PITCH * 2 else PHONE_PITCH
    val step = if (isLargeText) 2 else 4
    val steps = maxOf(1, Math.floor((maxOf(0.0, width) + gap) / (pitch * step)).toInt())
    return minOf(step * steps, MOST)
  }

  /** A column and its gap on the narrowest phone: four of them fill it. */
  private const val PHONE_PITCH = 88.0
  private const val MOST = 12
}
