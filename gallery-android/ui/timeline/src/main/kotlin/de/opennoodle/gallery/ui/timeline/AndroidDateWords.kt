package de.opennoodle.gallery.ui.timeline

import android.icu.text.DateFormat
import android.icu.text.DateIntervalFormat
import android.icu.text.NumberFormat
import android.icu.util.DateInterval
import android.icu.util.TimeZone
import android.icu.util.ULocale
import java.time.LocalDate
import java.util.Date
import java.util.Locale

/** The language's own forms, by what they say and not by a pattern of ours. Main thread. */
class AndroidDateWords(locale: Locale) : DateWords {
  private val locale = ULocale.forLocale(locale)
  private val formats = HashMap<String, DateFormat>()
  private val ranges = HashMap<String, DateIntervalFormat>()
  private val numbers = NumberFormat.getInstance(this.locale)

  private fun format(skeleton: String, date: LocalDate): String =
    formats.getOrPut(skeleton) { DateFormat.getInstanceForSkeleton(skeleton, locale).apply { timeZone = TimeZone.GMT_ZONE } }.format(date.millis())

  private fun interval(skeleton: String, from: LocalDate, to: LocalDate): String =
    ranges.getOrPut(skeleton) { DateIntervalFormat.getInstance(skeleton, locale).apply { timeZone = TimeZone.GMT_ZONE } }
      .format(DateInterval(from.millis().time, to.millis().time))

  private fun LocalDate.millis() = Date(toEpochDay() * DAY)

  override fun day(date: LocalDate) = format("MMMMd", date)
  override fun days(from: LocalDate, to: LocalDate) = interval(if (from.month == to.month) "MMMMd" else "MMMd", from, to)
  override fun weekdayAndYear(date: LocalDate) = range(format("EEEE", date), year(date), ", ")
  override fun month(date: LocalDate) = format("LLLL", date)
  override fun shortMonth(date: LocalDate) = format("LLL", date)
  override fun months(from: LocalDate, to: LocalDate) = interval("MMM", from, to)
  override fun shortDay(date: LocalDate) = format("MMMd", date)
  override fun year(date: LocalDate) = format("y", date)
  override fun monthAndYear(date: LocalDate) = format("yMMMM", date)
  override fun heading(date: LocalDate, thisYear: Int) = format(if (date.year == thisYear) "EEEEMMMMd" else "yMMMMEEEd", date)
  override fun full(date: LocalDate) = format("yMMMMEEEEd", date)
  override fun range(from: String, to: String) = range(from, to, " – ")
  override fun count(number: Int): String = numbers.format(number.toLong())

  private fun range(from: String, to: String, between: String) = from + between + to

  private companion object {
    const val DAY = 86_400_000L
  }
}
