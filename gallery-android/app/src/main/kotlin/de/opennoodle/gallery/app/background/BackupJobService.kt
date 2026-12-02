package de.opennoodle.gallery.app.background

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import de.opennoodle.gallery.app.GalleryApp
import de.opennoodle.gallery.core.backup.RunKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Hands what Android says about jobs on. What they do is in `BackgroundBackup`. */
class BackupJobService : JobService() {
  private val graph by lazy { (application as GalleryApp).graph }

  /** Until the app has come up, by the id of the job. */
  private val waiting = ConcurrentHashMap<Int, Job>()

  override fun onStartJob(params: JobParameters): Boolean {
    val kind = AndroidJobs.kindOf(params.jobId) ?: return false
    waiting[params.jobId] = graph.scope.launch {
      try {
        // Android ends the app if a transfer has shown nothing within ten seconds.
        if (kind == RunKind.Transfer && Build.VERSION.SDK_INT >= 34) {
          setNotification(params, BackupNotifications.PROGRESS, graph.notifications.progress(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
        graph.core.await().background.started(kind) { again -> jobFinished(params, again) }
        waiting -= params.jobId
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        graph.problem("a job", e)
        jobFinished(params, true)
      }
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean {
    val kind = AndroidJobs.kindOf(params.jobId) ?: return false
    val reason = if (Build.VERSION.SDK_INT >= 31) params.stopReason else null
    waiting.remove(params.jobId)?.let {
      it.cancel()
      return kind == RunKind.Upload || kind == RunKind.Transfer
    }
    return graph.coreNow()?.background?.stopped(kind, reason) ?: false
  }
}
