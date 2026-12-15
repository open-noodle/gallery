package de.opennoodle.gallery.feature.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The person widgets' redraw at local midnight while a birthday is close (`specs/2026-12-15-native-widgets-design.md`, "7. Birthdays",
 * Midnight): an inexact alarm that does not wake the phone, delivered when it next wakes, which is when a widget can be seen. No
 * exact-alarm permission is needed. Each person widget's work sets it again, so after a start of the phone, an update or a change of
 * time zone it is set when the widgets are next drawn.
 */
internal object Midnight {
  const val ACTION = "de.opennoodle.gallery.widget.MIDNIGHT"

  /** At [at], epoch milliseconds; null: not any more. */
  fun arm(context: Context, at: Long?) {
    val alarms = context.getSystemService(AlarmManager::class.java) ?: return
    val intent = PendingIntent.getBroadcast(
      context, 0, Intent(context, MidnightReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    if (at == null) alarms.cancel(intent) else alarms.set(AlarmManager.RTC, at, intent)
  }
}

/** The day changed: every person widget is drawn anew by its work, which sets the next alarm. */
class MidnightReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Midnight.ACTION) return
    boundWidgets(context).filterValues { it == WidgetKind.Person }.keys.forEach { WidgetWork.now(context, it, WidgetKind.Person) }
  }
}
