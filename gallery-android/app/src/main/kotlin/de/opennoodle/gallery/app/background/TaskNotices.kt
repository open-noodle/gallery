package de.opennoodle.gallery.app.background

import android.app.Notification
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
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgress
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a notification of a task says. Names are those a locked screen may show (`nameForOthers`). */
sealed interface TaskNotice {
  data class Downloading(val name: String, val done: Long, val total: Long?) : TaskNotice

  data class Downloaded(val name: String) : TaskNotice

  data class DownloadFailed(val name: String) : TaskNotice

  /** A change of many photos that takes a while: it goes on when the app is left. */
  data class Changing(val count: Long, val done: Long) : TaskNotice

  /** It was under way when the process ended, and nothing goes on with it. */
  data object Stopped : TaskNotice

  /** Over, and nothing to say: what is shown goes. */
  data object None : TaskNotice
}

/**
 * Downloads have a notification each, as in the Flutter app; a change of many photos has one once it takes longer than [CHANGES_AFTER].
 * Uploads are backup's, shares wait in the app. [since] is when [task] was first seen running.
 */
fun noticeOf(task: TaskProgress, since: Long, now: Long): TaskNotice = when (task.id.kind) {
  TaskKind.Download -> when (val state = task.state) {
    TaskState.Waiting -> TaskNotice.Downloading(task.label, 0, null)
    is TaskState.Running -> TaskNotice.Downloading(task.label, state.done, state.total)
    is TaskState.Done -> TaskNotice.Downloaded(task.label)
    is TaskState.Failed -> TaskNotice.DownloadFailed(task.label)
    TaskState.Cancelled -> TaskNotice.None
  }
  TaskKind.Bulk -> when (val state = task.state) {
    is TaskState.Running -> if (now - since >= CHANGES_AFTER && (state.total ?: 0) > 0) TaskNotice.Changing(state.total ?: 0, state.done) else TaskNotice.None
    else -> TaskNotice.None
  }
  TaskKind.Upload, TaskKind.Share -> TaskNotice.None
}

const val CHANGES_AFTER = 2_000L

/** Of what is shown now: those a process before left running are said to have stopped. */
fun stale(shown: List<ShownNotice>, mine: Set<String>): List<ShownNotice> = shown.filter { it.ongoing && it.channel == CHANNEL && it.tag !in mine }

class ShownNotice(val tag: String?, val id: Int, val channel: String?, val ongoing: Boolean)

const val CHANNEL = "tasks"

/** Tells of [tasks] outside the app. A cancel button ends a download (`TaskReceiver`). */
class TaskNotices(private val context: Context, private val strings: () -> Strings, private val tasks: TaskProgressStore, private val now: () -> Long = System::currentTimeMillis) {
  private val manager = context.getSystemService(NotificationManager::class.java)
  private val since = HashMap<TaskId, Long>()
  private val told = HashMap<TaskId, TaskNotice>()

  fun follow(scope: CoroutineScope) = scope.launch(Dispatchers.IO) {
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL, strings().get(S.actions_channel_tasks), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
    )
    stopped()
    tasks.tasks.collect { all ->
      show(all.values)
      delay(EVERY)
    }
  }

  private fun stopped() {
    val shown = manager.activeNotifications.map { ShownNotice(it.tag, it.id, it.notification.channelId, it.notification.flags and Notification.FLAG_ONGOING_EVENT != 0) }
    for (notice in stale(shown, emptySet())) post(notice.tag, notice.id, TaskNotice.Stopped, null)
  }

  /**
   * At sign-out, after the store was cleared: what was told, file and album names among it, is not left for the next user to see.
   * In step with [show], which may hold what was there a moment before.
   */
  @Synchronized
  fun clear() {
    for (shown in manager.activeNotifications) if (shown.notification.channelId == CHANNEL) manager.cancel(shown.tag, shown.id)
    told.clear()
    since.clear()
  }

  @Synchronized
  private fun show(all: Collection<TaskProgress>) {
    val time = now()
    for (task in all) {
      if (task.state is TaskState.Running) since.putIfAbsent(task.id, time)
      val notice = noticeOf(task, since[task.id] ?: time, time)
      if (told[task.id] == notice) continue
      told[task.id] = notice
      if (notice == TaskNotice.None) manager.cancel(task.id.id, task.id.kind.ordinal) else post(task.id.id, task.id.kind.ordinal, notice, task.id)
    }
    // Forgotten by the store: what is shown of them stays until it is swiped away, but is no longer followed.
    val here = all.mapTo(HashSet()) { it.id }
    told.keys.retainAll(here)
    since.keys.retainAll(here)
  }

  private fun post(tag: String?, id: Int, notice: TaskNotice, task: TaskId?) {
    val strings = strings()
    val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.notification).setSilent(true).setOnlyAlertOnce(true)
      .setGroup(GROUP).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN), PendingIntent.FLAG_IMMUTABLE))
    when (notice) {
      is TaskNotice.Downloading -> {
        builder.setContentTitle(strings.get(S.downloading)).setContentText(notice.name).setOngoing(true).setCategory(NotificationCompat.CATEGORY_PROGRESS)
          .setProgress(100, notice.total?.takeIf { it > 0 }?.let { (notice.done * 100 / it).toInt() } ?: 0, notice.total == null)
        if (task != null) builder.addAction(0, strings.get(S.cancel), cancel(task))
      }
      is TaskNotice.Downloaded -> builder.setContentTitle(strings.get(S.download_finished)).setContentText(notice.name).setAutoCancel(true)
      is TaskNotice.DownloadFailed -> builder.setContentTitle(strings.get(S.download_failed)).setContentText(notice.name).setAutoCancel(true)
      is TaskNotice.Changing -> builder.setContentTitle(strings.get(S.actions_changing, "count" to notice.count)).setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS).setProgress(notice.count.toInt(), notice.done.toInt(), false)
      TaskNotice.Stopped -> builder.setContentTitle(strings.get(S.actions_task_stopped)).setAutoCancel(true)
      TaskNotice.None -> return
    }
    // The public face says what it is, never a name.
    builder.setPublicVersion(
      NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.notification).setContentTitle(builder.build().extras.getCharSequence(Notification.EXTRA_TITLE)).build(),
    )
    try {
      manager.notify(tag, id, builder.build())
    } catch (_: SecurityException) {
      // Notifications are not allowed: the app says it when it is seen.
    }
  }

  private fun cancel(task: TaskId): PendingIntent = PendingIntent.getBroadcast(
    context, task.id.hashCode(), Intent(context, TaskReceiver::class.java).setAction(TaskReceiver.CANCEL).putExtra(TaskReceiver.KIND, task.kind.name).putExtra(TaskReceiver.ID, task.id),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )

  private companion object {
    const val GROUP = "tasks"
    const val EVERY = 500L
  }
}

/** The cancel button of a download. A process that has ended has nothing to cancel. */
class TaskReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != CANCEL) return
    val kind = intent.getStringExtra(KIND)?.let { name -> TaskKind.entries.firstOrNull { it.name == name } } ?: return
    val id = intent.getStringExtra(ID) ?: return
    val graph = (context.applicationContext as GalleryApp).graph
    val pending = goAsync()
    graph.scope.launch {
      try {
        graph.core.await().tasks.cancel(TaskId(kind, id))
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val CANCEL = "de.opennoodle.gallery.CANCEL_TASK"
    const val KIND = "kind"
    const val ID = "id"
  }
}
