package de.opennoodle.gallery.app.background

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import de.opennoodle.gallery.app.GalleryApp
import de.opennoodle.gallery.core.backup.RunKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Hands what Android says about jobs on. What they do is in `BackgroundBackup`. */
class BackupJobService : JobService() {
  private val graph by lazy { (application as GalleryApp).graph }

  private val waiting = WaitingJobs()

  override fun onStartJob(params: JobParameters): Boolean {
    val kind = AndroidJobs.kindOf(params.jobId) ?: return false
    waiting.start(graph.scope, params.jobId) {
      try {
        // Android ends the app if a transfer has shown nothing within ten seconds.
        if (kind == RunKind.Transfer && Build.VERSION.SDK_INT >= 34) {
          setNotification(params, BackupNotifications.PROGRESS, graph.notifications.progress(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
        graph.core.await().background.started(kind) { again -> jobFinished(params, again) }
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
    if (waiting.stop(params.jobId)) return kind == RunKind.Upload || kind == RunKind.Transfer
    return graph.coreNow()?.background?.stopped(kind, reason) ?: false
  }
}

/** Jobs that wait for the app to come up, by the id Android gave them. Once handed on, they wait no more. */
internal class WaitingJobs {
  private val waiting = ConcurrentHashMap<Int, Job>()

  fun start(scope: CoroutineScope, id: Int, block: suspend () -> Unit) {
    // Kept before it can begin: on a pool thread it may otherwise be over before it is kept, and would then wait for good.
    val job = scope.launch(start = CoroutineStart.LAZY) {
      try {
        block()
      } finally {
        waiting.remove(id, coroutineContext.job)
      }
    }
    waiting[id] = job
    job.start()
  }

  /** Cancels the one for [id] if it still waits; false when it was handed on, or there is none. */
  fun stop(id: Int): Boolean = waiting.remove(id)?.let { it.cancel(); true } ?: false
}
