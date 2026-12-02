package de.opennoodle.gallery.ui.timeline

import java.time.LocalDate

/** How dates are said in a language. */
interface DateWords {
  /** "3 March", also as the header of a day of this year. */
  fun day(date: LocalDate): String

  /** "3 – 5 March", "28 Feb – 3 Mar". Within one year. */
  fun days(from: LocalDate, to: LocalDate): String

  /** "Sunday, 2025". */
  fun weekdayAndYear(date: LocalDate): String

  /** "March", on its own. */
  fun month(date: LocalDate): String

  /** "Mar", on its own. */
  fun shortMonth(date: LocalDate): String

  /** "Feb – Mar". Within one year. */
  fun months(from: LocalDate, to: LocalDate): String

  /** "28 Feb" of a range that the years are said beside. */
  fun shortDay(date: LocalDate): String

  fun year(date: LocalDate): String

  /** "March 2025". */
  fun monthAndYear(date: LocalDate): String

  /** "Sunday 3 March" or, of another year, "Sun 3 March 2025". */
  fun heading(date: LocalDate, thisYear: Int): String

  /** For a screen reader: all of it. */
  fun full(date: LocalDate): String

  /** Two ends of a range. */
  fun range(from: String, to: String): String

  fun count(number: Int): String
}

/** The time on screen: a line to read and what is under it. [order] grows with time and says which way it rolls. */
data class TimeOnScreen(val line: String, val under: String, val order: Long) {
  companion object {
    /** [first] and [last] are the ends of what is on screen, in any order. */
    fun of(first: Int, last: Int, told: Period, words: DateWords): TimeOnScreen {
      val from = LocalDate.ofEpochDay(minOf(first, last).toLong())
      val to = LocalDate.ofEpochDay(maxOf(first, last).toLong())
      val order = to.toEpochDay()
      val isOneYear = from.year == to.year
      val isOneMonth = isOneYear && from.month == to.month
      val years = if (isOneYear) words.year(to) else words.range(words.year(from), words.year(to))
      return when (told) {
        Period.Year -> TimeOnScreen(years, "", order)
        Period.Month -> TimeOnScreen(
          when {
            isOneMonth -> words.month(to)
            isOneYear -> words.months(from, to)
            else -> words.range(words.shortMonth(from), words.shortMonth(to))
          },
          years, order,
        )
        Period.Day -> when {
          from == to -> TimeOnScreen(words.day(to), words.weekdayAndYear(to), order)
          isOneYear -> TimeOnScreen(words.days(from, to), years, order)
          else -> TimeOnScreen(words.range(words.shortDay(from), words.shortDay(to)), years, order)
        }
      }
    }
  }
}

/**
 * When the title rolls: once the time on screen has held still for a moment, and in a long scroll now and then. Never twice
 * within a second, so a scrub does not stack rolling titles up.
 */
class TitlePace {
  private var shownAt = Long.MIN_VALUE / 2
  private var changedAt = 0L

  /** The last seen, as a number that differs when it does. */
  private var seen = Long.MIN_VALUE
  private var shown = Long.MIN_VALUE

  /** The moment of the time of [value] is seen at [now]: 0 to show it now, else in how many ms to ask again; -1 when it is shown. */
  fun due(value: Long, now: Long): Long {
    if (value != seen) {
      seen = value
      changedAt = now
    }
    if (value == shown) return -1
    val wait = if (shown == Long.MIN_VALUE || now - shownAt > LONG) 0 else maxOf(changedAt + STILL, shownAt + LEAST) - now
    return maxOf(0, wait)
  }

  fun show(value: Long, now: Long) {
    shown = value
    shownAt = now
  }

  /** What comes next is shown at once, as after another list. */
  fun reset() {
    shown = Long.MIN_VALUE
    seen = Long.MIN_VALUE
  }

  private companion object {
    const val STILL = 320L
    const val LEAST = 1000L
    const val LONG = 1400L
  }
}
