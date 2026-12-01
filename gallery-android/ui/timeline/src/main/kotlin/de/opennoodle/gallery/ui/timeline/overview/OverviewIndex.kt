package de.opennoodle.gallery.ui.timeline.overview

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TileFlags
import java.time.LocalDate
import kotlin.math.max

/** A run of photos: one month, or one year. [end] is exclusive, [month] counts from year 0 and is a year's first one here. */
class Span(val start: Int, val end: Int, val month: Int) {
  val count: Int get() = end - start
  val year: Int get() = Math.floorDiv(month, 12)

  /** 0 is January. */
  val monthOfYear: Int get() = Math.floorMod(month, 12)

  operator fun contains(position: Int) = position in start until end
}

/** The days of one month: of day d, 1 to [size], how many photos and the first of them (-1). */
class MonthDays(val size: Int, val counts: IntArray, val firsts: IntArray)

/**
 * The months and years of a timeline and the photos their cards show. Made once per snapshot, off the main thread; reading it
 * costs nothing. It reads the snapshot's arrays only, so it is the same offline.
 */
class OverviewIndex private constructor(
  val snapshot: IndexSnapshot,
  val months: Array<Span>,
  val years: Array<Span>,
  private val firstMonths: IntArray,
  private val picks: Array<Array<IntArray>>,
  /** The photo of each year's card. */
  val covers: IntArray,
) {
  /** Of the photo a month is best told by: the color of its bar in the year's card. */
  fun color(month: Int): Int = snapshot.colors[picks[month][0][0]]

  /** Positions in [months] of those of a year, a position in [years]. */
  fun monthsOf(year: Int): IntRange = firstMonths[year] until firstMonths[year + 1]

  /** -1 when there are none. */
  fun monthAt(position: Int): Int = at(months, position)

  fun yearAt(position: Int): Int = at(years, position)

  /** Photos for a month's card of [count] tiles, newest first, the first one the largest. Fewer when the month has fewer. */
  fun picks(month: Int, count: Int): IntArray {
    val k = COUNTS.indexOf(count)
    require(k >= 0) { "no cards of $count tiles" }
    return picks[month][k]
  }

  fun days(month: Int): MonthDays {
    val span = months[month]
    val size = java.time.YearMonth.of(span.year, span.monthOfYear + 1).lengthOfMonth()
    val counts = IntArray(size + 1)
    val firsts = IntArray(size + 1) { -1 }
    val first = LocalDate.of(span.year, span.monthOfYear + 1, 1).toEpochDay().toInt()
    for (i in span.start until span.end) {
      val day = snapshot.days[i] - first + 1
      if (firsts[day] < 0) firsts[day] = i
      counts[day]++
    }
    return MonthDays(size, counts, firsts)
  }

  private fun at(spans: Array<Span>, position: Int): Int {
    if (position !in 0 until snapshot.size) return -1
    var low = 0
    var high = spans.size - 1
    while (low < high) {
      val middle = (low + high + 1) ushr 1
      if (spans[middle].start <= position) low = middle else high = middle - 1
    }
    return low
  }

  companion object {
    /** How many tiles a month's card may have: it depends on its width. */
    val COUNTS = intArrayOf(1, 2, 3, 4, 6, 7, 9, 10, 12)

    fun of(snapshot: IndexSnapshot): OverviewIndex {
      val starts = snapshot.sectionStarts
      val months = ArrayList<Span>()
      var from = 0
      var month = Int.MIN_VALUE
      for (k in starts.indices) {
        val date = LocalDate.ofEpochDay(snapshot.days[starts[k]].toLong())
        val here = date.year * 12 + date.monthValue - 1
        if (here == month) continue
        if (k > 0) months += Span(from, starts[k], month)
        from = starts[k]
        month = here
      }
      if (snapshot.size > 0) months += Span(from, snapshot.size, month)

      val years = ArrayList<Span>()
      val firstMonths = ArrayList<Int>()
      var first = 0
      for (k in 1..months.size) {
        if (k < months.size && months[k].year == months[first].year) continue
        if (months.isNotEmpty()) {
          years += Span(months[first].start, months[k - 1].end, months[first].year * 12)
          firstMonths += first
        }
        first = k
      }
      firstMonths += months.size
      return OverviewIndex(
        snapshot, months.toTypedArray(), years.toTypedArray(), firstMonths.toIntArray(),
        Array(months.size) { m -> Array(COUNTS.size) { picks(snapshot, months[m], COUNTS[it]) } },
        IntArray(years.size) { picks(snapshot, years[it], 1)[0] },
      )
    }

    /** The best photo of each of [count] equal parts, so that a card shows the whole period and not its first burst. */
    private fun picks(snapshot: IndexSnapshot, span: Span, count: Int): IntArray {
      val parts = minOf(count, span.count)
      return IntArray(parts) { k ->
        val a = span.start + (span.count.toLong() * k / parts).toInt()
        val b = span.start + (span.count.toLong() * (k + 1) / parts).toInt()
        best(snapshot, a, b)
      }
    }

    /** Looked for from the older end in steps that rarely change, so that a photo that comes in new does not change the cover. */
    private fun best(snapshot: IndexSnapshot, a: Int, b: Int): Int {
      val step = max(1, Integer.highestOneBit(max(1, (b - a) / SAMPLES)))
      var best = b - 1
      var most = Float.NEGATIVE_INFINITY
      var i = b - 1
      while (i >= a) {
        val color = snapshot.colors[i]
        val score = (if (color == 0) UNKNOWN else Shades.appeal(color)) - if (snapshot.flags[i] and TileFlags.VIDEO != 0) VIDEO else 0f
        if (score > most) {
          most = score
          best = i
        }
        i -= step
      }
      return best
    }

    private const val SAMPLES = 20

    /** A poster says less than a photo. */
    private const val VIDEO = .6f
    private const val UNKNOWN = -2f
  }
}
