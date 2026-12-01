package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.IndexSnapshot
import java.time.LocalDate
import kotlin.math.max

/**
 * The scrubber's arithmetic: where in the library a place on the track is. Places are fractions of the whole height, 0 to 1.
 */
class ScrubTrack(private val layout: GridLayout, private val snapshot: IndexSnapshot, private val maxScroll: Double) {
  /** The first photos of the months, for the steps of the scrubber. */
  private val months = if (layout.period == Period.Month) (if (layout.isFlow) layout.marks else layout.starts) else periodStarts(snapshot, Period.Month)

  /** Below this many months there is nothing to snap to (`kMinMonthsToEnableScrubberSnap`). */
  val snaps: Boolean get() = months.size >= MIN_MONTHS

  /** The scroll position of the month whose start is nearest to [fraction], just under the header of [readFrom] pixels. */
  fun snapped(fraction: Float, readFrom: Float): Double {
    val want = fraction * maxScroll
    var low = 0
    var high = months.size - 1
    while (low < high) {
      val middle = (low + high) / 2
      if (place(months[middle], readFrom) < want) low = middle + 1 else high = middle
    }
    if (low > 0 && want - place(months[low - 1], readFrom) < place(months[low], readFrom) - want) low--
    return if (low == 0) 0.0 else place(months[low], readFrom).coerceIn(0.0, maxScroll)
  }

  private fun place(position: Int, readFrom: Float) = layout.top(position) - layout.header - readFrom

  /** The scroll position one month before or after [scroll], for keys and screen readers. */
  fun month(scroll: Double, readFrom: Float, steps: Int): Double {
    // The last photo of the row: of months that start in it, the one the rows below belong to.
    var k = months.binarySearch(layout.at(if (layout.rtl) 0f else layout.width - 1f, scroll + readFrom + layout.header + 1, false))
    if (k < 0) k = max(0, -k - 2)
    val to = (k + steps).coerceIn(0, months.size - 1)
    return if (to == 0) 0.0 else place(months[to], readFrom).coerceIn(0.0, maxScroll)
  }

  /** First photo of each year and its place, the years in order. */
  fun years(): List<Pair<Int, Float>> {
    val out = ArrayList<Pair<Int, Float>>()
    for (start in months) {
      val year = LocalDate.ofEpochDay(snapshot.days[start].toLong()).year
      if (out.lastOrNull()?.first != year) out += year to ((layout.top(start) - layout.header - layout.first) / max(1.0, maxScroll)).toFloat().coerceIn(0f, 1f)
    }
    return out
  }

  /** The strongest color of each of [count] parts. */
  fun ribbon(count: Int, strength: (Int) -> Float): IntArray = IntArray(count) { k ->
    val from = layout.at(0f, layout.height * k / count, false)
    val to = layout.at(layout.width.toFloat(), layout.height * (k + 1) / count, false)
    var best = 0
    var score = -1f
    for (i in from..max(from, to) step max(1, (to - from) / 24)) {
      val color = snapshot.colors[i]
      if (color == 0) continue
      val s = strength(color)
      if (s > score) {
        score = s
        best = color
      }
    }
    best
  }

  private companion object {
    const val MIN_MONTHS = 12
  }
}
