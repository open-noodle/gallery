package de.opennoodle.gallery.feature.memories

import android.icu.text.DateFormat
import android.icu.text.DateIntervalFormat
import android.icu.util.DateInterval
import android.icu.util.TimeZone
import android.icu.util.ULocale
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.Strings
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** `memory_title.widget.dart` and `memory_card_text.dart`: titles in the viewer's language, of what the server knows. */
class MemoryWords(private val strings: Strings, private val today: () -> LocalDate = LocalDate::now, private val zone: () -> ZoneId = ZoneId::systemDefault) {
  private val locale: Locale get() = strings.locale.locale

  /** [photo] adds the age on it to a birthday. */
  fun title(memory: Memory, photo: AssetDetails? = null): String = when (memory.facts.kind) {
    MemoryKind.OnThisDay -> memory.facts.year?.let { strings.get(S.years_ago, "years" to today().year - it) } ?: strings.get(S.memory)
    MemoryKind.Birthday -> birthday(memory.facts, photo)
    MemoryKind.Rule, MemoryKind.Other -> memory.facts.title ?: rule(memory.facts) ?: strings.get(S.memory)
  }

  /** In the list many are the same number of years ago. */
  fun titleInList(memory: Memory): String = if (memory.facts.kind == MemoryKind.OnThisDay) day(memory) else title(memory)

  /** The day it is about, where the title does not say it. */
  fun subtitle(memory: Memory): String? = if (memory.facts.kind == MemoryKind.OnThisDay) day(memory) else null

  private fun day(memory: Memory) = long(Instant.ofEpochMilli(memory.memoryAt).atZone(ZoneOffset.UTC).toLocalDate())

  /** Where it was taken it was this day. */
  fun dateOf(photo: AssetDetails): LocalDate = photo.localDateTime?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    ?: Instant.ofEpochMilli(photo.createdAt).atZone(zone()).toLocalDate()

  fun date(photo: AssetDetails): String = long(dateOf(photo))

  /** When and where the photos of a slide were taken: the day, or from which to which, and the city of one alone. */
  internal fun line(slide: Slide): List<String> {
    val days = slide.shots.map { dateOf(it.details) }
    val first = days.min()
    val last = days.max()
    if (first == last) return listOfNotNull(long(first), slide.shot.photo.city.takeUnless { slide.isShared })
    // In UTC at noon, so that it is the same day whatever the device's zone.
    fun millis(day: LocalDate) = day.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    val format = DateIntervalFormat.getInstance(DateFormat.YEAR_MONTH_DAY, ULocale.forLocale(locale)).apply { timeZone = TimeZone.GMT_ZONE }
    return listOf(format.format(DateInterval(millis(first), millis(last))))
  }

  private fun long(day: LocalDate) = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(day)

  private fun birthday(facts: MemoryFacts, photo: AssetDetails?): String {
    val name = facts.personName ?: return strings.get(S.unknown)
    val age = facts.year?.let { year -> photo?.let { dateOf(it).year - year } }
    return if (age == null || age < 1) strings.get(S.birthday_memory_title, "name" to name) else strings.get(S.birthday_memory_title_with_age, "name" to name, "age" to age)
  }

  private fun rule(facts: MemoryFacts): String? {
    fun text(name: String) = facts.texts[name]
    fun number(name: String) = facts.numbers[name]
    fun said(key: StringKey, argument: String, value: String?) = value?.let { strings.get(key, argument to it) }
    val monthYear by lazy { number("year")?.let { year -> number("month")?.let { monthYear(year, it) } } }
    return when (facts.rule) {
      "birthday" -> said(S.memory_birthday_title, "name", text("personName"))
      "recent_trip" -> said(S.memory_recent_trip_title, "location", text("placeLabel"))
      "trip_anniversary" -> said(S.memory_trip_anniversary_title, "location", text("placeLabel"))
      "month_recap" -> monthYear
      "favorites_throwback" -> said(S.memory_favorites_throwback_title, "monthYear", monthYear)
      "video_moments" -> said(S.memory_video_moments_title, "monthYear", monthYear)
      "season_recap" -> SEASONS[text("season")]?.let { season ->
        // As text: as a number it would be grouped.
        number("seasonYear")?.let { strings.get(S.memory_season_recap_title, "season" to strings.get(season), "year" to "$it") }
      }
      "themed" -> THEMES[text("theme")]?.let { theme -> number("year")?.let { strings.get(S.memory_themed_title, "theme" to strings.get(theme), "year" to "$it") } }
      "on_this_day_place" -> said(S.memory_on_this_day_place_title, "city", text("city"))
      "people_together" -> text("personAName")?.let { a -> text("personBName")?.let { b -> strings.get(S.memory_people_together_title, "nameA" to a, "nameB" to b) } }
      "person_throwback" -> said(S.memory_person_throwback_title, "name", text("personName"))
      // As text, like a season's.
      "year_recap" -> facts.recapYear?.let { strings.get(S.recap_cover_year, "year" to "$it") }
      else -> null
    }
  }

  /** "September 2025", in the order and case of the language. */
  private fun monthYear(year: Int, month: Int): String? = try {
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMM")
    DateTimeFormatter.ofPattern(pattern, locale).format(YearMonth.of(year, month).atDay(1))
  } catch (_: DateTimeException) {
    null
  } catch (_: IllegalArgumentException) {
    null
  }

  private companion object {
    val SEASONS = mapOf("spring" to S.memory_season_spring, "summer" to S.memory_season_summer, "autumn" to S.memory_season_autumn, "winter" to S.memory_season_winter)
    val THEMES = mapOf(
      "sunset" to S.memory_theme_sunset, "beach" to S.memory_theme_beach, "food" to S.memory_theme_food, "mountains" to S.memory_theme_mountains,
      "snow" to S.memory_theme_snow, "city_night" to S.memory_theme_city_night,
    )
  }
}
