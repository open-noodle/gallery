package de.opennoodle.gallery.app.background

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import de.opennoodle.gallery.app.BackupScreens
import de.opennoodle.gallery.app.MainActivity
import de.opennoodle.gallery.app.R
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.backup.BackgroundBackup
import de.opennoodle.gallery.core.backup.BackupEngine
import de.opennoodle.gallery.feature.backup.BackupNotice
import de.opennoodle.gallery.feature.backup.Case
import de.opennoodle.gallery.feature.backup.Moments
import de.opennoodle.gallery.feature.backup.NoticeChannel
import de.opennoodle.gallery.feature.backup.Said
import de.opennoodle.gallery.feature.backup.Told
import de.opennoodle.gallery.feature.backup.detail
import de.opennoodle.gallery.feature.backup.isOver
import de.opennoodle.gallery.feature.backup.isWanted
import de.opennoodle.gallery.feature.backup.tellsCompleted
import de.opennoodle.gallery.feature.backup.notice
import de.opennoodle.gallery.feature.backup.sentence
import de.opennoodle.gallery.feature.backup.staleNotice
import de.opennoodle.gallery.feature.backup.uploadNotice
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * That backup has stopped, that photos could not be backed up, and the uploads somebody asked for. When to tell is decided in
 * `feature:backup`; never a file's name, which may be on a locked screen.
 */
class BackupNotices(
  private val context: Context, private val strings: () -> Strings, private val engine: BackupEngine, private val screens: BackupScreens,
  private val settings: StateFlow<AppSettings>, private val visible: StateFlow<Boolean>,
) {
  private val manager = context.getSystemService(NotificationManager::class.java)
  private val stored = context.getSharedPreferences("backup notices", Context.MODE_PRIVATE)
  private val turn = Mutex()

  fun follow(scope: CoroutineScope, tasks: TaskProgressStore, background: BackgroundBackup) {
    scope.launch(Dispatchers.IO) {
      engine.finished.collect { result ->
        look()
        if (!result.continues && tellsCompleted(result.uploaded, settings.value.notifications.backupCompleted, visible.value)) completed(result.uploaded)
      }
    }
    // Seen, or put right: what was shown goes.
    scope.launch(Dispatchers.IO) { visible.collect { if (it) look() } }
    scope.launch(Dispatchers.IO) {
      combine(tasks.tasks, background.running) { tasks, running ->
        // Those have a notification of their own, with everything that is on its way.
        if (running.isNotEmpty()) null else uploadNotice(tasks.values)
      }.distinctUntilChanged().conflate().collect { uploads ->
        if (uploads == null) {
          manager.cancel(UPLOADS)
          return@collect
        }
        val strings = strings()
        manager.notify(
          UPLOADS,
          builder(NoticeChannel.Progress, Intent.ACTION_MAIN)
            .setContentTitle(strings.get(S.uploading_media))
            .setContentText(strings.get(S.backup_uploads_notice, "done" to uploads.finished, "count" to uploads.total))
            .setProgress(100, ((uploads.part ?: 0f) * 100).toInt(), uploads.part == null)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS).setOngoing(true).setOnlyAlertOnce(true).setSilent(true).build(),
        )
        delay(EVERY)
      }
    }
  }

  private suspend fun look() = turn.withLock {
    val now = screens.now()
    if (isOver(now, told)) clear()
    notice(now, told, visible.value)?.takeIf { it.isWanted(settings.value.notifications.backupFailed) }?.let { tell(it, it.said(), PROBLEM) }
    Unit
  }

  /** "Backup completed": once a run is over, how many it backed up. Quiet when it says so again. */
  private fun completed(uploaded: Int) {
    val strings = strings()
    val text = strings.get(S.backup_say_some, "count" to uploaded)
    manager.notify(
      COMPLETED,
      builder(NoticeChannel.Completed, SHOW).setContentTitle(strings.get(S.notify_kind_backup_completed)).setContentText(text)
        .setCategory(Notification.CATEGORY_STATUS).setAutoCancel(true).setOnlyAlertOnce(true).build(),
    )
  }

  /** No upload may end to tell of it: every job goes with the session. */
  suspend fun sessionEnded() = look()

  /** The alarm. */
  suspend fun stale() = turn.withLock {
    val now = screens.now()
    if (visible.value) return@withLock
    staleNotice(now, told, settings.value.staleNotice)?.let { tell(it, it.said(), PROBLEM) }
    Unit
  }

  private fun BackupNotice.said() = when (this) {
    is BackupNotice.Failed -> Said(Case.Failed, count, safe, known = true)
    is BackupNotice.Blocked -> Said(case)
    is BackupNotice.Stale -> Said(Case.Stale, waiting, since = since, cause = Case.Queued)
  }

  private fun tell(notice: BackupNotice, said: Said, id: Int) {
    told = Told(notice)
    val strings = strings()
    val moments = Moments(strings, android.text.format.DateFormat.is24HourFormat(context))
    val now = System.currentTimeMillis()
    val text = listOfNotNull(strings.detail(said, moments, now, carriesOn = true), strings.get(S.backup_notice_tap)).joinToString(" ")
    manager.notify(
      id,
      builder(NoticeChannel.Problems, if (notice is BackupNotice.Failed) SHOW_FAILED else SHOW)
        .setContentTitle(strings.sentence(said, moments, now)).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setCategory(Notification.CATEGORY_STATUS).setAutoCancel(true).setOnlyAlertOnce(notice is BackupNotice.Failed).build(),
    )
  }

  private fun clear() {
    told = Told()
    manager.cancel(PROBLEM)
  }

  private fun builder(channel: NoticeChannel, action: String) = NotificationCompat.Builder(context, channel.id)
    .setSmallIcon(R.drawable.notification).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
    .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE))

  private var told: Told
    get() = Told.decode(stored.getString(TOLD, null))
    set(value) = stored.edit { putString(TOLD, value.encode()) }

  companion object {
    const val SHOW = "de.opennoodle.gallery.app.SHOW_BACKUP"
    const val SHOW_FAILED = "de.opennoodle.gallery.app.SHOW_FAILED"
    private const val PROBLEM = 3
    private const val UPLOADS = 4
    private const val COMPLETED = 5
    private const val TOLD = "told"
    private const val EVERY = 1_000L
  }
}
