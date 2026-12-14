package de.opennoodle.gallery.app.background

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import de.opennoodle.gallery.app.GalleryApp
import de.opennoodle.gallery.app.MainActivity
import de.opennoodle.gallery.app.R
import de.opennoodle.gallery.core.rest.notifications.Destination
import de.opennoodle.gallery.core.rest.notifications.Notice
import de.opennoodle.gallery.core.rest.notifications.NoticeKind
import de.opennoodle.gallery.core.rest.notifications.NoticePoster
import de.opennoodle.gallery.feature.notifications.NoticeChannels
import de.opennoodle.gallery.feature.notifications.noticeText
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Gallery's notifications as Android shows them (`specs/2026-12-14-mobile-notifications-design.md`, "Delivering (phones)"): one channel
 * per kind, a tag per notification so that a space's rows stay one, private on a locked screen with a public version that names nobody.
 * Opening goes to [MainActivity]; dismissing and the actions to [NoticeReceiver].
 */
class AndroidNoticePoster(private val context: Context, private val strings: () -> Strings) : NoticePoster {
  private val manager = context.getSystemService(NotificationManager::class.java)

  /** Again when the language changes: the names are the settings' to show. */
  fun channels() {
    val strings = strings()
    manager.createNotificationChannels(
      NoticeKind.entries.map { kind ->
        NotificationChannel(NoticeChannels.of(kind), strings.get(NoticeChannels.title(kind)), NotificationManager.IMPORTANCE_DEFAULT)
      } + NotificationChannel(NoticeChannels.SUMMARY, strings.get(S.notifications), NotificationManager.IMPORTANCE_DEFAULT),
    )
  }

  /** Turned off in Android's settings, one by one. */
  fun channelsOff(): Set<NoticeKind> =
    NoticeKind.entries.filterTo(HashSet()) { manager.getNotificationChannel(NoticeChannels.of(it))?.importance == NotificationManager.IMPORTANCE_NONE }

  override fun post(notice: Notice) {
    channels()
    val strings = strings()
    val text = strings.noticeText(notice)
    val kind = notice.kind
    val channel = kind?.let(NoticeChannels::of) ?: NoticeChannels.SUMMARY
    val destination = notice.rows.firstOrNull()?.target?.takeIf { !notice.summary }?.let(Destination::of) ?: Destination.App
    val open = PendingIntent.getActivity(
      context, notice.tag.hashCode(),
      Intent(context, MainActivity::class.java).setAction(OPEN).putExtra(TAG, notice.tag).putExtra(DESTINATION, destination.encode()),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val public = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.notification).setContentTitle(text.publicTitle).build()
    val builder = NotificationCompat.Builder(context, channel)
      .setSmallIcon(R.drawable.notification)
      .setContentTitle(text.title).setContentText(text.text).setStyle(NotificationCompat.BigTextStyle().bigText(text.text))
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
      .setCategory(NotificationCompat.CATEGORY_SOCIAL)
      .setContentIntent(open).setDeleteIntent(broadcast(DISMISS, notice.tag)).setAutoCancel(true)
      .setOnlyAlertOnce(true).setSilent(notice.update)
      .setWhen(notice.rows.maxOfOrNull { it.createdAt } ?: System.currentTimeMillis())
    if (kind != null) builder.addAction(0, strings.get(S.notify_action_turn_off), broadcast(TURN_OFF, notice.tag))
    if (kind == NoticeKind.SpaceNewAssets) builder.addAction(0, strings.get(S.notify_action_mute_week), broadcast(MUTE, notice.tag))
    manager.notify(notice.tag, ID, builder.build())
  }

  override fun withdraw(tag: String) = manager.cancel(tag, ID)

  override fun withdrawAll() {
    for (shown in manager.activeNotifications) if (shown.id == ID) manager.cancel(shown.tag, shown.id)
  }

  /** Inexact, and nobody is woken for it. */
  override fun wakeAt(at: Long?) {
    val alarms = context.getSystemService(AlarmManager::class.java)
    val intent = PendingIntent.getBroadcast(
      context, WAKE_REQUEST, Intent(context, NoticeReceiver::class.java).setAction(WAKE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    if (at == null) alarms.cancel(intent) else alarms.set(AlarmManager.RTC, at, intent)
  }

  private fun broadcast(action: String, tag: String) = PendingIntent.getBroadcast(
    context, "$action $tag".hashCode(), Intent(context, NoticeReceiver::class.java).setAction(action).putExtra(TAG, tag),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )

  companion object {
    /** Every one of ours has this id; the tag tells them apart. */
    const val ID = 7_100
    const val OPEN = "de.opennoodle.gallery.app.OPEN_NOTICE"
    const val DISMISS = "de.opennoodle.gallery.DISMISS_NOTICE"
    const val TURN_OFF = "de.opennoodle.gallery.TURN_OFF_NOTICE"
    const val MUTE = "de.opennoodle.gallery.MUTE_NOTICE"
    const val WAKE = "de.opennoodle.gallery.WAKE_NOTICES"
    const val TAG = "tag"
    const val DESTINATION = "destination"
    private const val WAKE_REQUEST = 7_101
  }
}

/** A notification of Gallery's was dismissed, or one of its buttons tapped, or what waited for the delivery hours may come now. */
class NoticeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.action ?: return
    val tag = intent.getStringExtra(AndroidNoticePoster.TAG)
    val graph = (context.applicationContext as GalleryApp).graph
    val pending = goAsync()
    graph.scope.launch {
      try {
        withTimeoutOrNull(LIMIT) {
          val notices = graph.core.await().galleryNotices
          when (action) {
            AndroidNoticePoster.DISMISS -> tag?.let { notices.dismissed(it) }
            AndroidNoticePoster.TURN_OFF -> tag?.let { notices.turnOff(it) }
            AndroidNoticePoster.MUTE -> tag?.let { notices.mute(it) }
            AndroidNoticePoster.WAKE -> notices.run()
          }
        }
      } catch (e: Exception) {
        graph.problem("a notification", e)
      } finally {
        pending.finish()
      }
    }
  }

  private companion object {
    /** Android allows ten seconds. */
    const val LIMIT = 9_000L
  }
}
