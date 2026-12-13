package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.IndexSnapshot
import kotlin.math.floor
import kotlin.math.max

enum class Period { Day, Month, Year }

/** How the days, months or years of a grid are told apart. */
enum class Arrangement {
  /** A heading above each. */
  Headings,

  /** Not at all: one wall of photos, with a mark where each starts. */
  Flow,

  /** Space between them. */
  Gaps,
}

/** Positions at which a new [period] starts. Days are runs already, so only their starts are looked at. */
fun periodStarts(snapshot: IndexSnapshot, period: Period): IntArray {
  if (period == Period.Day) return snapshot.sectionStarts
  val starts = IntArray(snapshot.sectionStarts.size)
  var n = 0
  var last = Int.MIN_VALUE
  for (start in snapshot.sectionStarts) {
    val key = periodOf(snapshot.days[start], period)
    if (key != last) {
      starts[n++] = start
      last = key
    }
  }
  return starts.copyOf(n)
}

/** The day itself, the month as months since year 0, or the year. */
fun periodOf(day: Int, period: Period): Int {
  if (period == Period.Day) return day
  // The calendar in whole numbers (eras of 400 years, years from March): a library has ten thousand days, and no object for each.
  val z = day + 719_468L
  val era = Math.floorDiv(z, 146_097L)
  val dayOfEra = z - era * 146_097
  val yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
  val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
  val fromMarch = (5 * dayOfYear + 2) / 153
  val month = (if (fromMarch < 10) fromMarch + 2 else fromMarch - 10).toInt()
  val year = (yearOfEra + era * 400 + if (month < 2) 1 else 0).toInt()
  return if (period == Period.Year) year else year * 12 + month
}

/**
 * Square cells in rows. Everything is arithmetic and a binary search, whatever the [size].
 *
 * A flow may start with [lead] empty cells, so that a photo under two fingers keeps its column when the number of columns
 * changes. With gaps the [header] is the space between two sections: the first one starts straight at the top.
 *
 * At one photo a row, with [shapes], each photo is as tall as its shape makes it ([isShaped]): rows are then found by a binary
 * search over the photos' tops, which such a grid keeps, one number per photo.
 */
class GridLayout(
  val size: Int,
  val width: Int,
  val cols: Int,
  val gap: Float,
  val period: Period,
  val arrangement: Arrangement,
  val header: Float,
  val topPad: Float,
  val bottomPad: Float,
  val rtl: Boolean,
  private val periods: IntArray,
  lead: Int = 0,
  /** Each photo's height over its width ([IndexSnapshot.shapes]); kept only at one photo a row. */
  private val shapes: ShortArray? = null,
) {
  /** One photo a row, each as tall as its own shape makes it (a square where it is not known), as iOS has its nearest level. */
  val isShaped: Boolean = cols == 1 && shapes != null && shapes.size == size

  /** Such a grid always starts at the start of a row. */
  val lead: Int = if (isShaped) 0 else lead

  val cell = (width - gap * (cols - 1)) / cols
  val pitch = cell + gap
  val isFlow get() = arrangement == Arrangement.Flow

  /** First position and top of each section. A flow is one. */
  val starts: IntArray = if (!isFlow) periods else if (size > 0) intArrayOf(0) else IntArray(0)
  val tops: DoubleArray
  val height: Double
  val sections: Int get() = starts.size

  /** Where each period starts in a flow. */
  val marks: IntArray get() = if (isFlow) periods else NONE

  /** Where the first photos begin, or their heading when they have one. */
  val first: Double get() = topPad.toDouble()

  /** With shapes, each photo's top. */
  private val photoTops: DoubleArray?

  init {
    tops = DoubleArray(starts.size)
    photoTops = if (isShaped) DoubleArray(size) else null
    var y = topPad.toDouble() - if (arrangement == Arrangement.Gaps) header else 0f
    for (k in starts.indices) {
      tops[k] = y
      y += header
      if (photoTops == null) y += rows(k) * pitch.toDouble() else for (i in starts[k] until end(k)) {
        photoTops[i] = y
        y += cellHeight(i) + gap
      }
    }
    height = y + bottomPad
  }

  /** The same wall, shifted by whole cells. */
  fun shifted(to: Int): GridLayout =
    if (to == lead || isShaped) this else GridLayout(size, width, cols, gap, period, arrangement, header, topPad, bottomPad, rtl, periods, to, shapes)

  /** How tall a photo's cell is: [cell], but for one at its own shape. */
  fun cellHeight(position: Int): Float {
    if (!isShaped || position !in 0 until size) return cell
    val shape = shapes!![position]
    return if (shape <= 0) cell else width * (shape / IndexSnapshot.Shape.UNIT.toFloat())
  }

  /** Where a row of a section starts, counted as [rows] counts them; past its end, rows of the [pitch] follow. */
  fun rowTop(section: Int, row: Int): Double {
    val tops = photoTops ?: return this.tops[section] + header + row * pitch.toDouble()
    val start = starts[section]
    val end = end(section)
    return when {
      row < 0 -> this.tops[section] + header + row * pitch.toDouble()
      start + row < end -> tops[start + row]
      else -> tops[end - 1] + cellHeight(end - 1) + gap + (start + row - end) * pitch.toDouble()
    }
  }

  /** How tall the photos of a row are. */
  fun rowHeight(section: Int, row: Int): Float =
    if (isShaped && row >= 0 && starts[section] + row < end(section)) cellHeight(starts[section] + row) else cell

  /** The row of a section a point down the content is in, counted as [rowTop] counts them: below 0 above the first one. */
  fun rowAt(section: Int, y: Double): Int {
    val tops = photoTops ?: return floor((y - this.tops[section] - header) / pitch).toInt()
    val start = starts[section]
    val end = end(section)
    if (start >= end || y < tops[start]) return floor((y - this.tops[section] - header) / pitch).toInt().coerceAtMost(-1)
    return lastAtOrAbove(tops, start, end, y) - start
  }

  /** The last of [from] until [until] whose top is at or above [y], by halving: tops only grow. */
  private fun lastAtOrAbove(tops: DoubleArray, from: Int, until: Int, y: Double): Int {
    var lo = from
    var hi = until - 1
    while (lo < hi) {
      val mid = (lo + hi + 1) ushr 1
      if (tops[mid] <= y) lo = mid else hi = mid - 1
    }
    return lo
  }

  /** The empty cells at the start that put a photo into a column, counted from the left edge. */
  fun leadFor(position: Int, visual: Int): Int = ((if (rtl) cols - 1 - visual else visual) - position).mod(cols)

  /** The mark a photo belongs to. */
  fun markOf(position: Int): Int = marks.binarySearch(position).let { if (it >= 0) it else max(0, -it - 2) }

  fun markEnd(mark: Int): Int = if (mark + 1 < marks.size) marks[mark + 1] else size

  fun end(section: Int): Int = if (section + 1 < starts.size) starts[section + 1] else size

  fun rows(section: Int): Int = (end(section) - starts[section] + lead + cols - 1) / cols

  fun sectionOf(position: Int): Int = starts.binarySearch(position).let { if (it >= 0) it else -it - 2 }

  fun sectionAt(y: Double): Int = tops.binarySearch(y).let { if (it >= 0) it else max(0, -it - 2) }

  fun x(column: Int): Float = (if (rtl) cols - 1 - column else column) * pitch

  /** The cell of a photo, counted from the start of its section. */
  fun slot(position: Int): Int = position - starts[sectionOf(position)] + lead

  fun left(position: Int): Float = x(slot(position) % cols)

  /** The column of a photo, counted from the left edge. */
  fun visual(position: Int): Int = (slot(position) % cols).let { if (rtl) cols - 1 - it else it }

  /** The row of a photo among all rows of photos. */
  fun rowOf(position: Int): Int {
    val section = sectionOf(position)
    var row = 0
    for (k in 0 until section) row += rows(k)
    return row + (position - starts[section] + lead) / cols
  }

  fun top(position: Int): Double {
    photoTops?.let { return it[position] }
    val section = sectionOf(position)
    return tops[section] + header + ((position - starts[section] + lead) / cols) * pitch.toDouble()
  }

  /** The photo at a point of the content, or the nearest one. [exact]: -1 for headings and empty cells. */
  fun at(x: Float, y: Double, exact: Boolean): Int {
    if (size == 0) return -1
    val section = sectionAt(y)
    photoTops?.let { tops -> return shapedAt(tops, section, x, y, exact) }
    val row = (y - tops[section] - header) / pitch
    val v = (x / pitch).toInt()
    val column = if (rtl) cols - 1 - v else v
    if (exact && (row < 0 || x < 0 || column !in 0 until cols)) return -1
    val position = starts[section] - lead + max(0, row.toInt()) * cols + column.coerceIn(0, cols - 1)
    if (exact && (position >= end(section) || position < starts[section])) return -1
    return position.coerceIn(starts[section], end(section) - 1)
  }

  private fun shapedAt(tops: DoubleArray, section: Int, x: Float, y: Double, exact: Boolean): Int {
    val start = starts[section]
    val position = lastAtOrAbove(tops, start, end(section), y)
    if (exact && (y < tops[position] || y >= tops[position] + cellHeight(position) || x < 0 || x >= width)) return -1
    return position
  }

  private companion object {
    val NONE = IntArray(0)
  }
}
