package de.opennoodle.gallery.core.model.grid

// Edit mode's geometry, moved from the Filters page's `SearchLayout.kt` (#1425): where each widget stands, the gap a lifted widget
// leaves, and autoscroll. Ported from the iOS build's `WidgetGridLayoutEditing.swift`.

/**
 * A page's grid: [columns] sharing [width], rows [cell] high with [gap] between, but for the rows whose height [rowHeights] gives (a
 * band's, as it measured itself). Rows past the list are [cell] high.
 */
data class GridGeometry(val width: Double, val columns: Int, val cell: Double, val gap: Double, val rowHeights: List<Double> = emptyList()) {
  /** From one column, or one [cell]-high row, to the next. */
  val pitchX: Double get() = (width + gap) / columns
  val pitchY: Double get() = cell + gap

  /** The same grid with the row heights [packed] makes: a band's row is [bandHeights]' height for it, every other row [cell]. */
  fun <ID : GridId> rows(packed: List<PackedGridItem<ID>>, bandHeights: Map<ID, Double>): GridGeometry {
    if (bandHeights.isEmpty()) return this
    val heights = MutableList(packed.maxOfOrNull { it.row + it.rows } ?: 0) { cell }
    for (p in packed) if (p.isBand) heights[p.row] = bandHeights[p.id] ?: cell
    return copy(rowHeights = heights)
  }

  /** Where each row of [rowHeights] starts. Without other heights than [cell], exactly row × (cell + gap). */
  val rowTops: List<Double> get() = rowHeights.indices.map(::top)

  /** Where [row] starts: row × (cell + gap), lower by what each taller row above it adds. */
  fun top(row: Int): Double = row * pitchY + taller(row)

  /** What the rows above [row] add to [cell] each. */
  private fun taller(row: Int): Double {
    var extra = 0.0
    for (r in 0 until minOf(row, rowHeights.size)) extra += rowHeights[r] - cell
    return extra
  }

  fun origin(p: PackedGridItem<*>) = GridPoint(p.column * pitchX, top(p.row))

  fun size(p: PackedGridItem<*>) = GridPoint(p.columns * pitchX - gap, p.rows * pitchY - gap + (taller(p.row + p.rows) - taller(p.row)))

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
