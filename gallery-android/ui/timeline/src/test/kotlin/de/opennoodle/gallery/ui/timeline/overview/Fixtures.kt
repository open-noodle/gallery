package de.opennoodle.gallery.ui.timeline.overview

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowSuccessors
import de.opennoodle.gallery.core.api.TimelineOrder
import java.time.LocalDate

internal fun day(year: Int, month: Int, day: Int = 1) = LocalDate.of(year, month, day).toEpochDay().toInt()

/** Photos of [days] in this order; each row's key is what [keys] says. */
internal fun listOf(days: IntArray, keys: LongArray = LongArray(days.size) { days.size - it.toLong() }, colors: IntArray? = null, flags: IntArray? = null, order: TimelineOrder = TimelineOrder.NewestFirst, successors: RowSuccessors = RowSuccessors.None) = IndexSnapshot(
  1, days.size, null, keys, days, colors ?: IntArray(days.size) { color(keys[it]) }, flags ?: IntArray(days.size) { 32 },
  days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray(), order, successors,
)

internal fun color(key: Long): Int = Shades.vivid(0xff000000.toInt() or ((key * 2_654_435_761L).toInt() and 0xffffff))

/** [perMonth] photos in every month of the years [from] down to [to], on every day of it in turn. */
internal fun months(from: Int = 2025, to: Int = 2012, perMonth: (Int, Int) -> Int = { year, month -> 3 + (year * 7 + month * 13) % 60 }): IndexSnapshot {
  val days = ArrayList<Int>()
  for (year in from downTo to) for (month in 12 downTo 1) {
    val count = perMonth(year, month)
    val length = java.time.YearMonth.of(year, month).lengthOfMonth()
    for (k in 0 until count) days += day(year, month, length - k * length / maxOf(1, count))
  }
  return listOf(days.toIntArray())
}

internal val PHONE = CardSizes(2.625f, 1f)

/** A phone's width without the margins, in its pixels. */
internal const val PHONE_WIDTH = 1080 - 2 * 12 * 2.625f
