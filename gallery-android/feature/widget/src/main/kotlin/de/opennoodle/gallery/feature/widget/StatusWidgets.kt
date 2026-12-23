package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The app's widgets, or null where the app does not start: it says why when it is opened. */
internal suspend fun widgetsOf(context: Context): Widgets? = try {
  (context.applicationContext as WidgetHost).widgets()
} catch (e: CancellationException) {
  throw e
} catch (_: Exception) {
  null
}

/** As the viewer's language says it, a moment said relative to [now]. */
internal fun WidgetText.text(strings: Strings, now: Long): String {
  said?.let { return it }
  val key = checkNotNull(key) { "a text with neither key nor words" }
  val arguments = args.map { (name, value) ->
    name to when (value) {
      is WidgetTime -> ago(value.at, now, strings.locale.locale)
      is WidgetDay -> day(value.at, now, strings.locale.locale)
      is WidgetWeekday -> Instant.ofEpochMilli(value.at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEEE", strings.locale.locale))
      is WidgetDate -> date(value.at, strings.locale.locale)
      is WidgetBytes -> size(value.bytes, strings.locale.locale)
      else -> value
    }
  }
  return strings.get(key, *arguments.toTypedArray())
}

/**
 * "now", "4 min. ago", "2 hr. ago", "yesterday", "Sunday", "3 Nov": as short as a widget's line wants it. Days count by the calendar
 * here, as people do; a week or more back is a date.
 */
internal fun ago(at: Long, now: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String {
  val formatter = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.SHORT, android.icu.text.DisplayContext.CAPITALIZATION_NONE)
  val minutes = maxOf(0L, (now - at) / 60_000)
  val then = Instant.ofEpochMilli(at).atZone(zone)
  val days = java.time.temporal.ChronoUnit.DAYS.between(then.toLocalDate(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
  return when {
    minutes < 1 -> formatter.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
    minutes < 60 -> formatter.format(minutes.toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
    days < 1 -> formatter.format((minutes / 60).toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.HOURS)
    days == 1L -> formatter.format(RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
    days < 7 -> then.format(DateTimeFormatter.ofPattern("EEEE", locale))
    else -> then.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMM"), locale))
  }
}

/** "today", "yesterday", "Sunday", "3 Nov": a day as people say it, by the calendar here; a week or more back is a date. */
internal fun day(at: Long, now: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String {
  val formatter = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.LONG, android.icu.text.DisplayContext.CAPITALIZATION_NONE)
  val then = Instant.ofEpochMilli(at).atZone(zone)
  val days = java.time.temporal.ChronoUnit.DAYS.between(then.toLocalDate(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
  return when {
    days <= 0L -> formatter.format(RelativeDateTimeFormatter.Direction.THIS, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
    days == 1L -> formatter.format(RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
    days < 7 -> then.format(DateTimeFormatter.ofPattern("EEEE", locale))
    else -> then.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMM"), locale))
  }
}

/** "22 Dec": a day by its date and abbreviated month, in the order the viewer's language puts them. */
internal fun date(at: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
  Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMM"), locale))

/**
 * "1.2 GiB": a size as the Cleanup screen says it (`feature/cleanup`, `bytes`), in binary units as the web and Flutter say them. A
 * feature does not see another's code, so it is said again here.
 */
internal fun size(count: Long, locale: Locale): String {
  if (count < 1024) return "$count B"
  val units = listOf("KiB", "MiB", "GiB", "TiB")
  var value = count / 1024.0
  var unit = 0
  while (value >= 1024 && unit < units.lastIndex) {
    value /= 1024
    unit++
  }
  return String.format(locale, if (value < 10) "%.1f %s" else "%.0f %s", value, units[unit])
}

/** A status widget's type grows with the user's up to this much: past it, a cell has no room for its words. */
internal const val MOST_SCALE = 1.3f

/** [sp] as large as the user's type, up to [MOST_SCALE]. */
@Composable
internal fun type(sp: Int): TextUnit {
  val scale = LocalContext.current.resources.configuration.fontScale
  return if (scale > MOST_SCALE) (sp * MOST_SCALE / scale).sp else sp.sp
}

/** What a status widget says instead: sign in, wait for the app, nothing found. Without [strings] the app did not start. */
@Composable
internal fun StatusMessageView(strings: Strings?, message: StatusMessage?, icon: Int = R.drawable.widget_photo) {
  val large = LocalContext.current.resources.configuration.fontScale > 1.3f
  Column(GlanceModifier.fillMaxSize().padding(if (large) 8.dp else 12.dp), Alignment.CenterVertically, Alignment.CenterHorizontally) {
    if (!large || strings == null) Image(ImageProvider(icon), null, GlanceModifier.size(28.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary))
    if (strings == null) return@Column
    if (!large) Spacer(GlanceModifier.height(8.dp))
    Text(
      strings.get(
        when (message) {
          null, StatusMessage.SignedOut -> S.widget_sign_in
          StatusMessage.SpaceMissing -> S.widget_space_missing
          StatusMessage.PhotosWaiting -> S.widget_photos_waiting
          StatusMessage.NoSpaces -> S.spaces_empty_title
          StatusMessage.BackupWaiting -> S.widget_backup_open_app
          StatusMessage.AlbumMissing -> S.widget_album_missing
          StatusMessage.AlbumEmpty -> S.widget_album_empty
          StatusMessage.SpaceEmpty -> S.widget_space_empty
          StatusMessage.PersonMissing -> S.widget_person_missing
          StatusMessage.PersonEmpty -> S.widget_person_empty
          StatusMessage.BirthdaysWaiting -> S.widget_birthdays_waiting
          StatusMessage.BirthdaysMissing -> S.widget_birthdays_missing
          StatusMessage.CleanupWaiting -> S.widget_cleanup_waiting
          StatusMessage.CleanupUnavailable -> S.widget_cleanup_unavailable
        },
      ),
      GlanceModifier.semantics { testTag = "message" },
      TextStyle(GlanceTheme.colors.onSurface, if (large) 11.sp else 13.sp, textAlign = TextAlign.Center), maxLines = if (large) 3 else 4,
    )
  }
}
