package de.opennoodle.gallery.feature.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The redraw at local midnight of the widgets whose words name the day (`specs/2026-12-15-native-widgets-design.md`, "7. Birthdays",
 * Midnight): one inexact alarm that does not wake the phone, delivered when it next wakes, which is when a widget can be seen. No
 * exact-alarm permission is needed. Each such widget's work sets it again, and so does the app when it starts; the clock set, another
 * time zone, a start of the phone and an update of the app ask for that work, since each may have moved the day or lost the alarm.
 * Not the date's own broadcast, which a receiver in the manifest does not get, and not WorkManager, whose delays under Doze have no bound.
 */
internal object Midnight {
  const val ACTION = "de.opennoodle.gallery.widget.MIDNIGHT"

  /** What moves the day, or loses the alarm. */
  val AGAIN = setOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)

  /** The widgets whose words change at midnight. */
  val KINDS = setOf(WidgetKind.Person, WidgetKind.Birthdays)

  /** At [at], epoch milliseconds; null: not any more. */
  fun arm(context: Context, at: Long?) {
    val alarms = context.getSystemService(AlarmManager::class.java) ?: return
    val intent = PendingIntent.getBroadcast(
      context, 0, Intent(context, MidnightReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    if (at == null) alarms.cancel(intent) else alarms.set(AlarmManager.RTC, at, intent)
  }
}

/** The day changed, or may have: every widget that names it is drawn anew by its work, which sets the next alarm. */
class MidnightReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Midnight.ACTION && intent.action !in Midnight.AGAIN) return
    boundWidgets(context).filterValues { it in Midnight.KINDS }.forEach { (id, kind) -> WidgetWork.now(context, id, kind) }
  }
}
