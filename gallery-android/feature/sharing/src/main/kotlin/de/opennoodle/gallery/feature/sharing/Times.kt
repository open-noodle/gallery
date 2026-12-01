package de.opennoodle.gallery.feature.sharing

import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.AbsoluteUnit
import android.icu.text.RelativeDateTimeFormatter.Direction
import android.icu.text.RelativeDateTimeFormatter.RelativeUnit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Epoch milliseconds. A test's stands still. */
val LocalClock = staticCompositionLocalOf<() -> Long> { System::currentTimeMillis }

internal sealed interface Ago {
  data object Now : Ago
  data class Minutes(val count: Long) : Ago
  data class Hours(val count: Long) : Ago
  data class Days(val count: Long) : Ago

  /** So long ago that the day says more. */
  data object Date : Ago

  companion object {
    /** What is said to come later than now has just happened: clocks differ. */
    fun of(at: Long, now: Long): Ago {
      val since = now - at
      return when {
        since < TimeUnit.MINUTES.toMillis(1) -> Now
        since < TimeUnit.HOURS.toMillis(1) -> Minutes(TimeUnit.MILLISECONDS.toMinutes(since))
        since < TimeUnit.DAYS.toMillis(1) -> Hours(TimeUnit.MILLISECONDS.toHours(since))
        since < TimeUnit.DAYS.toMillis(7) -> Days(TimeUnit.MILLISECONDS.toDays(since))
        else -> Date
      }
    }
  }
}

@Composable
internal fun ago(at: Long): String {
  val locale = LocalStrings.current.locale.locale
  val words = RelativeDateTimeFormatter.getInstance(locale)
  return when (val ago = Ago.of(at, now())) {
    Ago.Now -> words.format(Direction.PLAIN, AbsoluteUnit.NOW)
    is Ago.Minutes -> words.format(ago.count.toDouble(), Direction.LAST, RelativeUnit.MINUTES)
    is Ago.Hours -> words.format(ago.count.toDouble(), Direction.LAST, RelativeUnit.HOURS)
    is Ago.Days -> words.format(ago.count.toDouble(), Direction.LAST, RelativeUnit.DAYS)
    Ago.Date -> day(at, locale)
  }
}

internal fun day(at: Long, locale: Locale): String =
  DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

internal fun dayAndTime(at: Long, locale: Locale): String =
  DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
