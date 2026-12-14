package de.opennoodle.gallery.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import de.opennoodle.gallery.app.background.AndroidNoticePoster
import de.opennoodle.gallery.feature.notifications.NoticeChannels
import java.util.UUID

/**
 * What Gallery's notifications on the phone are, as a test reads them. Android takes in a notification, and a cancel, after `notify`
 * and `cancel` have returned, one after another: one of the test's own, posted last and seen, means everything before it is in.
 */
class NoticeShade(private val context: Context) {
  private val manager = context.getSystemService(NotificationManager::class.java)

  private fun listed() = manager.activeNotifications.filter { it.id == AndroidNoticePoster.ID }

  fun seen(): List<StatusBarNotification> {
    val tag = "settled:${UUID.randomUUID()}"
    manager.createNotificationChannel(android.app.NotificationChannel(NoticeChannels.SUMMARY, "Notifications", NotificationManager.IMPORTANCE_DEFAULT))
    manager.notify(tag, AndroidNoticePoster.ID, Notification.Builder(context, NoticeChannels.SUMMARY).setSmallIcon(android.R.drawable.stat_notify_sync).build())
    until("$tag shows") { listed().any { it.tag == tag } }
    manager.cancel(tag, AndroidNoticePoster.ID)
    until("$tag goes") { listed().none { it.tag == tag } }
    return listed()
  }

  private fun until(what: String, check: () -> Boolean) {
    val end = SystemClock.uptimeMillis() + 20_000
    while (!check()) {
      check(SystemClock.uptimeMillis() < end) { what }
      Thread.sleep(20)
    }
  }
}
