package de.opennoodle.gallery.feature.widget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Every widget changes its photo by itself, every 20 minutes as far as the system lets it. Without a constraint on the network:
 * the system's asks for the internet, which a server at home may be without, and a photo may be here anyway.
 */
internal object WidgetWork {
  private const val ID = "id"
  private const val KIND = "kind"
  private const val AGAIN = "again"
  private const val MINUTES = 20L

  fun schedule(context: Context, id: Int, kind: WidgetKind) {
    val work = PeriodicWorkRequestBuilder<RefreshWorker>(MINUTES, TimeUnit.MINUTES).setInputData(data(id, kind, again = false))
      .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
    // One that is there keeps its rhythm.
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(periodic(id), ExistingPeriodicWorkPolicy.UPDATE, work)
  }

  /** [again]: the photo stays, see [WidgetRefresher.refresh]. A little later then: a widget that is resized is asked for every step. */
  fun now(context: Context, id: Int, kind: WidgetKind, again: Boolean = false) {
    val work = OneTimeWorkRequestBuilder<RefreshWorker>().setInputData(data(id, kind, again))
    if (again) work.setInitialDelay(1, TimeUnit.SECONDS)
    WorkManager.getInstance(context).enqueueUniqueWork(if (again) resized(id) else once(id), ExistingWorkPolicy.REPLACE, work.build())
  }

  fun cancel(context: Context, id: Int) {
    val manager = WorkManager.getInstance(context)
    for (name in listOf(periodic(id), once(id), resized(id))) manager.cancelUniqueWork(name)
  }

  /** The user took [id] away: what it showed goes. */
  fun forget(context: Context, id: Int, kind: WidgetKind) {
    cancel(context, id)
    now(context, id, kind)
  }

  fun periodic(id: Int) = "widget-$id"
  fun once(id: Int) = "widget-$id-now"
  fun resized(id: Int) = "widget-$id-resized"

  fun data(id: Int, kind: WidgetKind, again: Boolean) = workDataOf(ID to id, KIND to kind.name, AGAIN to again)

  fun id(worker: CoroutineWorker) = worker.inputData.getInt(ID, 0)
  fun kind(worker: CoroutineWorker) = WidgetKind.entries.firstOrNull { it.name == worker.inputData.getString(KIND) }
  fun again(worker: CoroutineWorker) = worker.inputData.getBoolean(AGAIN, false)
}

/** Its name is in the work that is waiting on phones: it stays. */
class RefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
  override suspend fun doWork(): Result {
    val kind = WidgetWork.kind(this) ?: return Result.failure()
    val id = WidgetWork.id(this)
    val widgets = try {
      (applicationContext as WidgetHost).widgets()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // The app does not start now. Its log says why, and the next time is never far.
      return Result.success()
    }
    if (!widgets.refresh(id, kind, WidgetWork.again(this))) WidgetWork.cancel(applicationContext, id)
    return Result.success()
  }
}
