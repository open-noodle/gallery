package de.opennoodle.gallery.feature.memories

import android.icu.text.MeasureFormat
import android.icu.text.MeasureFormat.FormatWidth
import android.icu.text.NumberFormat
import android.icu.util.LocaleData
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.icu.util.ULocale
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapPhoto
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dates, numbers and distances of a recap, in the reader's language. Its days are those of the photos' own places, so no zone moves them.
 * [region] says whether people think in miles there.
 */
class RecapWords(private val strings: Strings, private val year: Int, private val is24: Boolean, private val region: Locale) {
  private val locale: Locale get() = strings.locale.locale
  private val numbers = NumberFormat.getInstance(locale).apply { maximumFractionDigits = 0 }
  private val percents = NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 0 }

  /** [skeleton]: what it says, in the order and the words of the language. */
  private fun said(skeleton: String, of: TemporalAccessor) = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(of)

  /** Without its year, which the recap is of. */
  fun day(day: LocalDate): String = said("MMMMd", day)

  /** By itself, not as in a date. */
  fun month(month: Int, width: MonthWidth = MonthWidth.Long): String =
    DateTimeFormatter.ofPattern(width.pattern, locale).format(LocalDate.of(2024, month.coerceIn(1, 12), 15))

  enum class MonthWidth(internal val pattern: String) { Long("LLLL"), Short("LLL"), Letter("LLLLL") }

  fun hour(hour: Int): String = said(if (is24) "H" else "ha", LocalTime.of(hour.coerceIn(0, 23), 0))
  fun number(number: Int): String = numbers.format(number.toLong())
  fun percent(share: Double): String = percents.format(share)

  fun distance(kilometers: Int): String {
    val inMiles = LocaleData.getMeasurementSystem(ULocale.forLocale(region)) != LocaleData.MeasurementSystem.SI
    val measure = if (inMiles) Measure((kilometers / KILOMETERS_A_MILE).roundToInt(), MeasureUnit.MILE) else Measure(kilometers, MeasureUnit.KILOMETER)
    return MeasureFormat.getInstance(locale, FormatWidth.SHORT).formatMeasures(measure)
  }

  fun photos(count: Int): String = strings.get(S.memory_assets_count, "count" to count)
  fun days(count: Int): String = strings.get(S.recap_day_count, "count" to count)
  fun countries(count: Int): String = strings.get(S.recap_countries, "count" to count)

  /** As text: as a number the year would be grouped. */
  fun title(): String = strings.get(S.recap_cover_year, "year" to "$year")
  fun joined(vararg parts: String?): String = parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")

  /** A headline, and what it does not say. */
  data class Said(val title: String, val text: String)

  /** Under the map. */
  fun travels(recap: Recap): Said {
    val cities = strings.get(S.recap_cities, "count" to recap.cityCount)
    val isAbroad = recap.countryCount > 1
    return Said(
      if (isAbroad) countries(recap.countryCount) else cities,
      joined(
        cities.takeIf { isAbroad }, if (recap.tripCount > 0) strings.get(S.recap_trips, "count" to recap.tripCount) else null,
        if (recap.kilometers > 0) strings.get(S.recap_distance, "distance" to distance(recap.kilometers)) else null,
      ),
    )
  }

  /** Against the year before. Null without one, and where it rounds to nothing. */
  fun change(recap: Recap): String? {
    val before = recap.previousCount?.takeIf { it > 0 } ?: return null
    val change = recap.count.toDouble() / before - 1
    if (abs(change) < .005) return null
    return strings.get(if (change > 0) S.recap_more_than_before else S.recap_less_than_before, "percent" to percent(abs(change)))
  }

  private companion object {
    const val KILOMETERS_A_MILE = 1.609344
  }
}

@Composable
internal fun rememberRecapWords(year: Int): RecapWords {
  val strings = LocalStrings.current
  val context = LocalContext.current
  val region = LocalConfiguration.current.locales[0]
  return remember(strings, year, region) { RecapWords(strings, year, DateFormat.is24HourFormat(context), region) }
}

/** Up to [count] different photos from all over it. */
internal fun Recap.spread(count: Int): List<RecapPhoto> {
  val all = (periods.map { it.photo } + firstPhoto + lastPhoto).filterNotNull().distinctBy { it.photo.id }
  return if (all.size <= count) all else List(count) { all[it * all.size / count] }
}

/** For every day of the year, whether it has a photo. */
internal fun Recap.dots(): List<Boolean> {
  val first = LocalDate.of(year, 1, 1)
  val taken = days.toHashSet()
  return List(first.lengthOfYear()) { first.plusDays(it.toLong()) in taken }
}

internal fun List<Int>.indexOfMost(): Int? = indices.maxByOrNull { this[it] }
