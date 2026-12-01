package de.opennoodle.gallery.app.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import de.opennoodle.gallery.app.MainActivity
import de.opennoodle.gallery.app.R
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.core.backup.BackupEngine
import de.opennoodle.gallery.core.backup.BackgroundBackup
import de.opennoodle.gallery.core.backup.BackupSettings
import de.opennoodle.gallery.core.backup.ProgressCounter
import de.opennoodle.gallery.core.backup.RunKind
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Date

/**
 * What backup shows outside the app: how much is left, and a way to stop it. Never a file's name: it may be on a locked screen.
 * Short whatever there is to say, so nothing of it is cut off.
 */
class BackupNotifications(private val context: Context, private val strings: StringsLoader) {
  private val manager = context.getSystemService(NotificationManager::class.java)
  @Volatile private var last: ProgressCounter.Progress? = null

  private fun strings(): Strings = strings.load(LanguageSetting.wrap(context).resources.configuration)

  /** Again when the language changes: the names are the settings' to show. */
  fun channels() {
    val strings = strings()
    manager.createNotificationChannels(
      listOf(
        NotificationChannel(CHANNEL_PROGRESS, strings.get(S.backup_channel_progress), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        NotificationChannel(CHANNEL_PROBLEMS, strings.get(S.backup_channel_problems), NotificationManager.IMPORTANCE_DEFAULT),
      ),
    )
  }

  fun progress(): Notification {
    channels()
    val strings = strings()
    val now = last
    val left = now?.left?.takeIf { it > 0 }
    return builder(CHANNEL_PROGRESS)
      .setContentTitle(strings.get(S.backup))
      .setContentText(if (left != null) strings.get(S.backup_progress_left, "count" to left) else strings.get(S.backup_background_service_default_notification))
      .setProgress(100, now?.percent ?: 0, left == null)
      .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
      .addAction(0, strings.get(S.pause), broadcast(BackupReceiver.PAUSE))
      .build()
  }

  private fun paused(until: Long): Notification {
    val strings = strings()
    return builder(CHANNEL_PROGRESS)
      .setContentTitle(strings.get(S.backup_paused_until, "time" to DateFormat.getTimeFormat(context).format(Date(until))))
      .setSilent(true).setTimeoutAfter((until - System.currentTimeMillis()).coerceAtLeast(1))
      .addAction(0, strings.get(S.resume), broadcast(BackupReceiver.RESUME))
      .build()
  }

  private fun builder(channel: String) = NotificationCompat.Builder(context, channel)
    .setSmallIcon(R.drawable.notification)
    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
    .setCategory(NotificationCompat.CATEGORY_PROGRESS)
    .setContentIntent(
      PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN), PendingIntent.FLAG_IMMUTABLE),
    )

  private fun broadcast(action: String) =
    PendingIntent.getBroadcast(context, 0, Intent(context, BackupReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

  /** Shows progress while a transfer runs, and while anything is on its way and no screen of the app is up. */
  fun follow(scope: CoroutineScope, engine: BackupEngine, background: BackgroundBackup, settings: Flow<BackupSettings?>, visible: StateFlow<Boolean>) {
    scope.launch(Dispatchers.Default) {
      combine(background.running, engine.uploading.map { it.isNotEmpty() }.distinctUntilChanged(), visible) { running, uploads, visible ->
        val asked = running.any { it == RunKind.Transfer || it == RunKind.Service }
        if (asked) SHOW else if (uploads && !visible && running.isNotEmpty()) SHOW_SOON else HIDE
      }.distinctUntilChanged().collectLatest { what ->
        if (what == HIDE) {
          // The next one counts anew.
          delay(LINGER)
          last = null
          manager.cancel(PROGRESS)
          return@collectLatest
        }
        val counter = ProgressCounter()
        // A photo or two are no reason to show anything.
        if (what == SHOW_SOON) delay(QUIET)
        while (true) {
          val next = counter.of(engine.status().totals?.waiting)
          if (next != last) {
            last = next
            manager.notify(PROGRESS, progress())
          }
          delay(EVERY)
        }
      }
    }
    scope.launch(Dispatchers.Default) {
      settings.map { it?.takeIf { it.enabled }?.pausedUntil?.takeIf { until -> until > System.currentTimeMillis() } }.distinctUntilChanged().collect { until ->
        if (until == null) manager.cancel(PAUSED) else manager.notify(PAUSED, paused(until))
      }
    }
  }

  companion object {
    const val CHANNEL_PROGRESS = "backup.progress"
    const val CHANNEL_PROBLEMS = "backup.problems"
    const val PROGRESS = 1
    const val PAUSED = 2
    private const val EVERY = 2_000L
    private const val QUIET = 3_000L
    private const val LINGER = 1_000L
    private const val HIDE = 0
    private const val SHOW_SOON = 1
    private const val SHOW = 2
  }
}
