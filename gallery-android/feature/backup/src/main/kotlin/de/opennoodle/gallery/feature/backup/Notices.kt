package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgress
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey

/** What Android lets the user turn off one by one. [id] never changes once it has shipped. */
enum class NoticeChannel(val id: String, val title: StringKey) {
  /** What is on its way. Silent. */
  Progress("backup.progress", S.backup_channel_progress),

  /** Backup has stopped, or some photos cannot be backed up. */
  Problems("backup.problems", S.backup_channel_problems),

  /** A run backed photos up, where that is wanted (`NotificationSettings.backupCompleted`). */
  Completed("backup.completed", S.notify_kind_backup_completed),
}

/** "Backup completed", where it is wanted: a run that backed photos up, while no screen of the app is up. */
fun tellsCompleted(uploaded: Int, wanted: Boolean, visible: Boolean): Boolean = wanted && uploaded > 0 && !visible

/** Told only where "Backup failed" is wanted; that backup has stopped for days has a switch of its own (`staleNotice`). */
fun BackupNotice.isWanted(failedWanted: Boolean): Boolean = failedWanted || this is BackupNotice.Stale

/** What to tell while no screen shows it. */
sealed interface BackupNotice {
  /** Some could not be backed up; [safe] are. */
  data class Failed(val count: Int, val safe: Int) : BackupNotice

  /** Something only the user can put right. */
  data class Blocked(val case: Case) : BackupNotice

  /** Not everything was backed up since [since]. */
  data class Stale(val since: Long, val waiting: Int) : BackupNotice
}

/** [notice] as it was last told, and for how many photos. */
data class Told(val notice: BackupNotice? = null) {
  fun encode(): String? = when (notice) {
    null -> null
    is BackupNotice.Failed -> "failed ${notice.count} ${notice.safe}"
    is BackupNotice.Blocked -> "blocked ${notice.case.name}"
    is BackupNotice.Stale -> "stale ${notice.since} ${notice.waiting}"
  }

  companion object {
    /** What another version wrote is nothing told. */
    fun decode(text: String?): Told {
      val parts = text.orEmpty().split(' ')
      fun number(at: Int) = parts.getOrNull(at)?.toLongOrNull()
      return Told(
        when (parts.first()) {
          "failed" -> number(1)?.let { count -> number(2)?.let { BackupNotice.Failed(count.toInt(), it.toInt()) } }
          "blocked" -> Case.entries.firstOrNull { it.name == parts.getOrNull(1) }?.let(BackupNotice::Blocked)
          "stale" -> number(1)?.let { since -> number(2)?.let { BackupNotice.Stale(since, it.toInt()) } }
          else -> null
        },
      )
    }
  }
}

/**
 * What to say now, or null to say nothing new. Once for each thing: more photos that fail are news, and fewer are not. Nothing is
 * said while a screen of the app is up, and what is put right is taken back with [isOver].
 */
fun notice(s: Situation, told: Told, visible: Boolean): BackupNotice? {
  val status = s.status ?: return null
  if (visible || !status.enabled) return null
  val said = say(s)
  val now = when (said.case) {
    Case.Failed -> BackupNotice.Failed(said.count, said.safe)
    Case.NoPhotoAccess, Case.NeedsLocation, Case.DeviceFull, Case.LocalNetwork, Case.QuotaFull, Case.CannotRead, Case.WrongServer, Case.SessionEnded -> BackupNotice.Blocked(said.case)
    else -> return null
  }
  val before = told.notice
  return when {
    now == before -> null
    now is BackupNotice.Failed && before is BackupNotice.Failed && now.count <= before.count -> null
    else -> now
  }
}

/** [told] is not so any more: what was shown about it goes. */
fun isOver(s: Situation, told: Told): Boolean {
  if (s.status == null) return false
  val said = say(s)
  return when (val notice = told.notice) {
    null -> false
    is BackupNotice.Failed -> s.status.totals?.let { it.failingCount + it.unreadable == 0 } == true
    is BackupNotice.Blocked -> said.case != notice.case && said.case !in setOf(Case.Loading, Case.Checking, Case.Looking)
    is BackupNotice.Stale -> s.background.goodAt?.let { it > notice.since } == true
  }
}

/**
 * The alarm went off. It is inexact and may come late or after everything was put right, so it looks again: told only while it is
 * true, wanted, and not told for the same time before.
 */
fun staleNotice(s: Situation, told: Told, wanted: Boolean): BackupNotice.Stale? {
  val status = s.status ?: return null
  val good = s.background.staleSince ?: return null
  // Those that cannot be read are not backed up either: they keep it from being whole (BackgroundBackup.isGood), so they are counted.
  val waiting = status.totals?.let { it.pending + it.unreadable } ?: 0
  if (!wanted || !status.enabled || waiting == 0 || s.now - good < STALE_AFTER) return null
  return BackupNotice.Stale(good, waiting).takeIf { (told.notice as? BackupNotice.Stale)?.since != good }
}

/** Uploads somebody asked for, as one notification. [part] is null while none has begun. */
data class UploadNotice(val finished: Int, val failed: Int, val total: Int, val part: Float?)

/** Null when there are none that are not done. */
fun uploadNotice(tasks: Collection<TaskProgress>): UploadNotice? {
  val uploads = tasks.filter { it.id.kind == TaskKind.Upload && it.state != TaskState.Cancelled }
  if (uploads.none { it.state == TaskState.Waiting || it.state is TaskState.Running }) return null
  val finished = uploads.count { it.state is TaskState.Done }
  val begun = uploads.mapNotNull { (it.state as? TaskState.Running)?.let { run -> run.total?.let { total -> run.done.toFloat() / total.coerceAtLeast(1) } } }
  val part = if (finished == 0 && begun.isEmpty()) null else (finished + begun.sum()) / uploads.size
  return UploadNotice(finished, uploads.count { it.state is TaskState.Failed }, uploads.size, part?.coerceIn(0f, 1f))
}
