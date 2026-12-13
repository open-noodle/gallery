package de.opennoodle.gallery.feature.sharing.links

import androidx.compose.runtime.Composable
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.util.concurrent.TimeUnit

/** How long a link is still good for, in the largest unit of which there is one (`shared_link_item.dart`). */
internal sealed interface Expiry {
  data object Never : Expiry
  data object Expired : Expiry
  data class Days(val count: Int) : Expiry
  data class Hours(val count: Int) : Expiry
  data class Minutes(val count: Int) : Expiry
  data class Seconds(val count: Int) : Expiry

  companion object {
    fun of(expiresAt: Long?, now: Long): Expiry {
      if (expiresAt == null) return Never
      val left = expiresAt - now
      if (left <= 0) return Expired
      val days = TimeUnit.MILLISECONDS.toDays(left)
      val hours = TimeUnit.MILLISECONDS.toHours(left)
      return when {
        // More than half a day more is another day.
        days > 0 -> Days((days + if (hours % 24 > 12) 1 else 0).toInt())
        hours > 0 -> Hours(hours.toInt())
        TimeUnit.MILLISECONDS.toMinutes(left) > 0 -> Minutes(TimeUnit.MILLISECONDS.toMinutes(left).toInt())
        else -> Seconds(TimeUnit.MILLISECONDS.toSeconds(left).toInt().coerceAtLeast(1))
      }
    }
  }
}

@Composable
internal fun text(expiry: Expiry): String = when (expiry) {
  Expiry.Never -> tr(S.shared_link_expires_never)
  Expiry.Expired -> tr(S.expired)
  is Expiry.Days -> tr(if (expiry.count == 1) S.shared_link_expires_day else S.shared_link_expires_days, "count" to expiry.count)
  is Expiry.Hours -> tr(if (expiry.count == 1) S.shared_link_expires_hour else S.shared_link_expires_hours, "count" to expiry.count)
  is Expiry.Minutes -> tr(if (expiry.count == 1) S.shared_link_expires_minute else S.shared_link_expires_minutes, "count" to expiry.count)
  is Expiry.Seconds -> tr(if (expiry.count == 1) S.shared_link_expires_second else S.shared_link_expires_seconds, "count" to expiry.count)
}

/** The choices there are (`shared_link_edit.page.dart`). */
internal enum class ExpiryPreset(val millis: Long?) {
  Never(null), HalfHour(TimeUnit.MINUTES.toMillis(30)), Hour(TimeUnit.HOURS.toMillis(1)), SixHours(TimeUnit.HOURS.toMillis(6)), Day(TimeUnit.DAYS.toMillis(1)),
  Week(TimeUnit.DAYS.toMillis(7)), Month(TimeUnit.DAYS.toMillis(30)), Quarter(TimeUnit.DAYS.toMillis(90)), Year(TimeUnit.DAYS.toMillis(365));

  fun expiresAt(now: Long): Long? = millis?.let { now + it }
}

@Composable
internal fun text(preset: ExpiryPreset): String = when (preset) {
  ExpiryPreset.Never -> tr(S.never)
  ExpiryPreset.HalfHour -> tr(S.shared_link_edit_expire_after_option_minutes, "count" to 30)
  ExpiryPreset.Hour -> tr(S.shared_link_edit_expire_after_option_hour)
  ExpiryPreset.SixHours -> tr(S.shared_link_edit_expire_after_option_hours, "count" to 6)
  ExpiryPreset.Day -> tr(S.shared_link_edit_expire_after_option_day)
  ExpiryPreset.Week -> tr(S.shared_link_edit_expire_after_option_days, "count" to 7)
  ExpiryPreset.Month -> tr(S.shared_link_edit_expire_after_option_days, "count" to 30)
  ExpiryPreset.Quarter -> tr(S.shared_link_edit_expire_after_option_months, "count" to 3)
  ExpiryPreset.Year -> tr(S.shared_link_edit_expire_after_option_year, "count" to 1)
}
