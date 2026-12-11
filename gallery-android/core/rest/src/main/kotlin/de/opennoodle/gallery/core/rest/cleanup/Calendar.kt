package de.opennoodle.gallery.core.rest.cleanup

import java.time.LocalDate
import java.time.MonthDay

/** A date as the server keys it: month*100+day. */
fun monthDayOf(date: LocalDate): Int = date.monthValue * 100 + date.dayOfMonth

fun monthDayOf(monthDay: MonthDay): Int = monthDay.monthValue * 100 + monthDay.dayOfMonth

fun toMonthDay(monthDay: Int): MonthDay = MonthDay.of(monthDay / 100, monthDay % 100)

/** Days in a month of the cleanup year, in which February has 29: a cell is a date across all years. */
fun daysIn(month: Int): Int = MonthDay.of(month, 1).month.maxLength()

/**
 * The first date after [from], going forward and wrapping at the year's end, that has photos and is not reviewed yet (the web's
 * `nextUnreviewedDay`). Null when every date is reviewed or empty.
 */
fun nextUnreviewedDay(days: List<CalendarDay>, from: Int): Int? {
  val candidates = days.filter { it.monthDay != from && it.photos > 0 && !it.reviewed }.map { it.monthDay }.sorted()
  return candidates.firstOrNull { it > from } ?: candidates.firstOrNull()
}

/** The pace "About N minutes" assumes for one photo of a rewind (the web's `REWIND_SECONDS_PER_PHOTO`). */
const val REWIND_SECONDS_PER_PHOTO = 4

/** Whole minutes a date's rewind takes at that pace, or null below one (the web's `rewindMinutes`). */
fun rewindMinutes(photos: Int): Int? = Math.round(photos * REWIND_SECONDS_PER_PHOTO / 60.0).toInt().takeIf { it >= 1 }

/** The year with the most photos on a date; on a tie the most recent (the web's `busiestYear`). */
fun busiestYear(years: List<RewindYear>): RewindYear? =
  years.fold(null as RewindYear?) { best, y -> if (best == null || y.count > best.count || (y.count == best.count && y.year > best.year)) y else best }

/** The most common city, or null when none has one (the web's `dominantCity`); the first to reach the most wins a tie. */
fun dominantCity(photos: List<CleanupPhoto>): String? {
  val counts = HashMap<String, Int>()
  var best: String? = null
  for (photo in photos) {
    val city = photo.city?.takeIf { it.isNotEmpty() } ?: continue
    val count = (counts[city] ?: 0) + 1
    counts[city] = count
    if (best == null || count > counts.getValue(best)) best = city
  }
  return best
}

/** The calendar's shades (the web's `shadeScale`): quartiles of the dates that have photos, so one huge date does not wash out the rest. */
class ShadeScale(counts: Iterable<Int>) {
  private val sorted = counts.filter { it > 0 }.sorted()
  private fun at(p: Double) = if (sorted.isEmpty()) 0 else sorted[(Math.ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]
  private val q1 = at(.25)
  private val q2 = at(.5)
  private val q3 = at(.75)
  private val max = sorted.lastOrNull() ?: 0

  /** 0 for none, then 1 to 4 by quartile (the web's `shadeLevel`). */
  fun level(count: Int): Int = when {
    count <= 0 || max <= 0 -> 0
    count >= max -> 4
    count <= q1 -> 1
    count <= q2 -> 2
    count <= q3 -> 3
    else -> 4
  }
}
