package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import java.util.UUID

/**
 * Something with parts that runs, as [tasks] shows it. It failed when a part of it did. What has ended stays until it is removed, or
 * until [KEPT] later ones have, so that a screen that comes back can say how it went.
 */
class TaskRun private constructor(private val tasks: TaskProgressStore, val id: TaskId, private val parts: Int) {
  private var passed = 0
  private var error: AppError? = null
  private var ended = false

  @Synchronized
  fun done(count: Int = 1) = pass(count)

  @Synchronized
  fun failed(reason: AppError, count: Int = 1) {
    error = error ?: reason
    pass(count)
  }

  /** Of the part under way, in its own unit when it is the only one. */
  @Synchronized
  fun progress(done: Long, total: Long?) {
    if (ended) return
    if (parts == 1) tasks.move(id, TaskState.Running(done, total))
    else if (total != null && total > 0) tasks.move(id, TaskState.Running(passed * PART + done * PART / total, parts * PART))
  }

  /** What has ended does not change any more. */
  @Synchronized
  fun end(cancelled: Boolean = false) {
    if (ended) return
    ended = true
    tasks.move(id, if (cancelled) TaskState.Cancelled else error?.let { TaskState.Failed(it) } ?: TaskState.Done())
    tasks.forget(KEPT)
  }

  private fun pass(count: Int) {
    if (ended) return
    passed += count
    tasks.move(id, if (id.kind == TaskKind.Share) TaskState.Running(passed * PART, parts * PART) else TaskState.Running(passed.toLong(), parts.toLong()))
  }

  companion object {
    const val KEPT = 50
    private const val PART = 1_000L

    fun begin(tasks: TaskProgressStore, kind: TaskKind, parts: Int, label: String, verb: ActionVerb? = null): TaskRun {
      val id = TaskId(kind, "${UUID.randomUUID()}")
      tasks.put(TaskProgress(id, label, TaskState.Running(0, parts.toLong()), verb))
      return TaskRun(tasks, id, parts)
    }

    /** [work] as a task that [TaskProgressStore.cancel] ends. Undispatched: however soon that is, the task ends. [onBegin] is told its id. */
    fun <T> start(
      scope: CoroutineScope, tasks: TaskProgressStore, kind: TaskKind, parts: Int, label: String, errorOf: (Throwable) -> AppError,
      onBegin: (TaskId) -> Unit = {}, work: suspend (TaskRun) -> T,
    ): Deferred<T> {
      val run = begin(tasks, kind, parts, label)
      onBegin(run.id)
      val job = scope.async(start = CoroutineStart.UNDISPATCHED) {
        var cancelled = false
        try {
          work(run)
        } catch (e: CancellationException) {
          cancelled = true
          throw e
        } catch (e: Throwable) {
          run.failed(errorOf(e))
          throw e
        } finally {
          run.end(cancelled)
        }
      }
      tasks.cancels(run.id, job)
      return job
    }
  }
}

val TaskState.hasEnded: Boolean get() = this !is TaskState.Waiting && this !is TaskState.Running

internal class TaskJobs {
  private val jobs = HashMap<TaskId, Job>()

  @Synchronized
  fun put(id: TaskId, job: Job) {
    jobs[id] = job
    job.invokeOnCompletion { remove(id) }
  }

  @Synchronized
  private fun remove(id: TaskId) {
    jobs.remove(id)
  }

  @Synchronized
  operator fun get(id: TaskId): Job? = jobs[id]

  fun cancelAll() = synchronized(this) { jobs.values.toList() }.forEach { it.cancel() }
}
