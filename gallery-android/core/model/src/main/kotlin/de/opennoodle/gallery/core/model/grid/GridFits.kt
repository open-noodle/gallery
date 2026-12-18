package de.opennoodle.gallery.core.model.grid

import kotlin.math.abs
import kotlin.math.ln

/**
 * A resize handle's touch area beyond its own square (#1425; iOS `HandleReach`): further in, up and to the start, never further out,
 * and never where a − takes touches (its own at the top start, the neighbours' past the end and bottom edges).
 */
object HandleReach {
  /** A rectangle by its edges, in the handle's coordinates. */
  data class Box(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val isEmpty: Boolean get() = maxX <= minX || maxY <= minY

    fun meets(other: Box): Boolean = minX < other.maxX && other.minX < maxX && minY < other.maxY && other.minY < maxY
  }

  /**
   * The area beyond [square] that takes the handle's touches too, null where there is none. [widget]: the widget's frame; [reach]: how
   * much further in; [badge]: a −'s touch square; [inside]: how far a −'s centre is inside its widget's corner; [gap]: between widgets.
   */
  fun more(square: Box, widget: Box, reach: Double, badge: Double, inside: Double, gap: Double): Box? {
    val clear = badge / 2 - inside - gap
    val own = badge / 2 + inside
    val more = Box(maxOf(square.minX - reach, widget.minX + own), maxOf(square.minY - reach, widget.minY + own), widget.maxX - clear, widget.maxY - clear)
    return more.takeUnless { it.isEmpty }
  }
}

/** How a widget's items fill its card when there are fewer than its grid holds (#1425; iOS `TileFit`): fewer, larger places. */
object TileFit {
  /**
   * How many items each row holds, for [count] items in at most [maxColumns] × [maxRows] places across [width] × [height] with [gap]
   * between. [aspect]: the width over height the items look best at. Kept ([stretch] false), as faces are: the arrangement whose places
   * hold the largest item of that shape, no larger than [largest] (null: no cap), the largest an item is drawn, as a width at that shape; a
   * tie goes to fewer empty places, then to fewer columns. So where several arrangements draw every item at its largest, the one with
   * fewer columns and more rows fills the card rather than one row over an empty band. Stretched, as covers are: a short last
   * row's items share its whole width, and the arrangement whose worst place is closest to that shape, so one cover stretched across a
   * row is never averaged away by good ones (four on a wide card are two and two, not three and one); a tie goes to the closer places on
   * average, then to fewer columns.
   */
  fun rows(count: Int, maxColumns: Int, maxRows: Int, width: Double, height: Double, gap: Double, aspect: Double, stretch: Boolean, largest: Double? = null): List<Int> {
    val n = minOf(count, maxColumns * maxRows)
    if (n <= 0 || maxColumns <= 0 || maxRows <= 0) return emptyList()
    // Compared in order, lower is better: stretched, the worst place's distance from the shape, then the mean; kept, the item a place
    // holds (negated), then the empty places.
    var best: List<Int>? = null
    var bestScore = emptyList<Double>()
    for (columns in 1..maxColumns) {
      val lines = (n + columns - 1) / columns
      if (lines > maxRows) continue
      val rows = (0 until lines).map { minOf(columns, n - it * columns) }
      val across = rows.max()
      val h = (height - (lines - 1) * gap) / lines
      fun w(k: Int) = (width - (k - 1) * gap) / k
      val score = if (stretch) {
        val off = rows.flatMap { k -> List(k) { abs(ln(w(k) / h / aspect)) } }
        listOf(off.max(), off.sum() / n)
      } else {
        listOf(-minOf(w(across), h * aspect, largest ?: Double.POSITIVE_INFINITY), (across * lines - n).toDouble())
      }
      // Columns rise through the loop, so only a strictly better arrangement replaces one with fewer.
      if (best != null && !better(score, bestScore)) continue
      best = rows
      bestScore = score
    }
    return best.orEmpty()
  }

  /** Whether [a] is lower than [b] in the first place they differ by more than rounding. */
  private fun better(a: List<Double>, b: List<Double>): Boolean {
    for ((x, y) in a.zip(b)) if (abs(x - y) > 1e-9) return x < y
    return false
  }
}
