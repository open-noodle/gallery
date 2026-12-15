package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.ui.design.strings.S

/**
 * Uploads accepted since the shelf was written, as an upload extension of its own saw them (iOS). [accepted]: epoch milliseconds,
 * newest last. Android uploads in the app's process, which writes the shelf itself.
 */
data class BackupProgress(val accepted: List<Long> = emptyList(), val lastAcceptedAt: Long? = null)

/**
 * What the Backup widget shows at one size (`specs/2026-12-15-native-widgets-design.md`, "4. Backup"): the ring at [percent], in red
 * while [alert], with [title] and [detail], and from medium up an [action]. [time]: when the server last took a photo of this phone.
 */
data class BackupPlan(
  val message: StatusMessage? = null,
  val state: String? = null,
  val total: Int = 0,
  val done: Int = 0,
  val waiting: Int = 0,
  val time: Long? = null,
  val alert: Boolean = false,
  val percent: Int? = null,
  val label: WidgetText? = null,
  val title: WidgetText? = null,
  val detail: WidgetText? = null,
  val action: WidgetText? = null,
  val inline: WidgetText? = null,
  val link: String? = LINK,
  val reload: PlanReload = PlanReload.Never,
) {
  /** Backup is off: the action turns it on rather than backing up. */
  val isOff: Boolean get() = state == "off"

  companion object {
    const val LINK = "backup"
  }
}

object BackupPlanner {
  /**
   * The Backup widget at [family], from the shelf's backup and, on iOS, the upload extension's [progress]: uploads accepted after the
   * shelf was written count as done. A state of a later version draws as idle. Small says what waits, or why backup stopped; medium
   * how many of how many and the action; the lock screen's circle only the ring and its inline line one sentence.
   */
  fun plan(contents: ShelfContents, family: String, progress: BackupProgress? = null): BackupPlan {
    val shelf = when (contents) {
      ShelfContents.SignedOut -> return BackupPlan(StatusMessage.SignedOut, link = null)
      ShelfContents.Waiting -> return BackupPlan(StatusMessage.BackupWaiting)
      is ShelfContents.Ready -> contents.shelf
    }
    val backup = shelf.backup ?: return BackupPlan(StatusMessage.BackupWaiting)
    val since = progress?.accepted.orEmpty().count { it > shelf.writtenAt }
    val done = minOf(backup.total, backup.done + since)
    val waiting = maxOf(0, backup.waiting - since)
    val time = listOfNotNull(backup.lastUploadAt, progress?.lastAcceptedAt).maxOrNull()
    val state = backup.stateName
    val alert = state == "paused" || state == "failed"
    val percent = if (backup.total <= 0) null else if (waiting > 0) minOf(99, (done.toLong() * 100 / backup.total).toInt()) else 100
    val stopped = when (state) {
      "paused" -> WidgetText.of(S.paused)
      "failed" -> WidgetText.of(S.failed)
      "off" -> WidgetText.of(S.widget_backup_off)
      else -> null
    }
    val why = backup.reason?.takeIf { alert }?.let(WidgetText::said)
    val base = BackupPlan(
      state = state, total = backup.total, done = done, waiting = waiting, time = time, alert = alert, percent = percent,
      label = percent?.let { WidgetText.of(S.widget_backup_ring_label, "percent" to it) },
    )
    return when (family) {
      PulsePlanner.INLINE -> base.copy(
        label = null,
        inline = when {
          state == "off" -> WidgetText.of(S.widget_backup_off)
          waiting == 0 -> WidgetText.of(S.widget_backup_all_done)
          else -> WidgetText.of(S.widget_backup_waiting_inline, "count" to waiting)
        },
      )
      PulsePlanner.CIRCULAR, PulsePlanner.RECTANGULAR -> base
      WidgetRefresher.SMALL -> base.copy(
        title = stopped ?: if (waiting > 0) WidgetText.of(S.widget_backup_waiting, "count" to waiting) else WidgetText.of(S.widget_backup_all_done),
        detail = when {
          state == "off" -> null
          alert -> why
          else -> time?.let { WidgetText.of(S.widget_backup_backed_up_ago, "time" to WidgetTime(it)) }
        },
      )
      else -> base.copy(
        title = stopped ?: if (waiting > 0) WidgetText.of(S.widget_backup_photos_waiting, "count" to waiting) else WidgetText.of(S.widget_backup_all_done),
        detail = when {
          state == "off" -> null
          alert -> why
          backup.total > 0 -> WidgetText.of(S.widget_backup_progress, "done" to done, "total" to backup.total)
          else -> null
        },
        action = if (state == "off") WidgetText.of(S.widget_backup_turn_on) else WidgetText.of(S.widget_backup_now),
      )
    }
  }
}
