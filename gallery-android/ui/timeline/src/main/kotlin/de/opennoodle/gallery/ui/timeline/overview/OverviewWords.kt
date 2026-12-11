package de.opennoodle.gallery.ui.timeline.overview

import android.icu.text.DateFormat
import android.icu.text.NumberFormat
import android.icu.util.TimeZone
import android.icu.util.ULocale
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import java.time.LocalDate
import java.util.Date

/** What Years and Months say, written or read aloud. Months are 0 to 11. */
interface OverviewWords {
  fun year(year: Int): String

  /** "March", on its own. */
  fun month(span: Span): String

  /** "March 2025". */
  fun monthAndYear(span: Span): String

  /** "3 March 2025". */
  fun day(epochDay: Int): String

  /** "3". */
  fun number(number: Int): String
  fun photos(count: Int): String

  /** One letter or so per month. */
  val initials: List<String>

  /** A card: what it is, how much is in it, what a tap does. */
  fun card(period: String, count: Int, showsMonths: Boolean): String

  /** "March 2025, 12 photos". */
  fun entry(period: String, count: Int): String
  val scrubber: String
}

/** In the language's own forms, by what they say and not by a pattern of ours. Main thread. */
class AppOverviewWords(private val strings: Strings) : OverviewWords {
  private val locale = ULocale.forLocale(strings.locale.locale)
  private val formats = HashMap<String, DateFormat>()
  private val numbers = NumberFormat.getInstance(locale)

  private fun format(skeleton: String, date: LocalDate): String =
    formats.getOrPut(skeleton) { DateFormat.getInstanceForSkeleton(skeleton, locale).apply { timeZone = TimeZone.GMT_ZONE } }
      .format(Date(date.toEpochDay() * 86_400_000L))

  private fun date(span: Span) = LocalDate.of(span.year, span.monthOfYear + 1, 1)

  override fun year(year: Int) = format("y", LocalDate.of(year, 1, 1))
  override fun month(span: Span) = format("LLLL", date(span))
  override fun monthAndYear(span: Span) = format("yMMMM", date(span))
  override fun day(epochDay: Int) = format("yMMMMd", LocalDate.ofEpochDay(epochDay.toLong()))
  override fun number(number: Int): String = numbers.format(number.toLong())
  override fun photos(count: Int) = strings.get(S.timeline_overview_photo_count, "count" to count)
  override val initials = (1..12).map { format("LLLLL", LocalDate.of(2024, it, 1)) }

  override fun card(period: String, count: Int, showsMonths: Boolean) = strings.get(
    S.timeline_overview_card_semantics, "period" to period, "countLabel" to photos(count),
    "action" to strings.get(if (showsMonths) S.timeline_overview_show_months else S.timeline_overview_show_days),
  )

  override fun entry(period: String, count: Int) = "$period, ${photos(count)}"
  override val scrubber get() = strings.get(S.timeline_scrubber)
}
