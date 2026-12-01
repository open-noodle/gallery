package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

enum class TaskKind { Upload, Download, Share, Action }

enum class TaskState {
  Running, Done,

  /** Some of it failed, or all. */
  Failed,
  Cancelled,
}

/**
 * Something that goes on whatever screen is up: [done] and [failed] of [total] photos. [fraction] counts what is half done, such
 * as bytes of one file. [verb] of an action; [name] of the only file.
 */
data class Task(
  val id: Long,
  val kind: TaskKind,
  val total: Int,
  val verb: ActionVerb? = null,
  val name: String? = null,
  val done: Int = 0,
  val failed: Int = 0,
  val current: Double = 0.0,
  val state: TaskState = TaskState.Running,
  /** The first failure, for the sentence that names it. */
  val error: AppError? = null,
) {
  val fraction: Double get() = if (total == 0) 1.0 else ((done + failed + current) / total).coerceIn(0.0, 1.0)
  val isRunning: Boolean get() = state == TaskState.Running
}

/**
 * The one store of everything that runs: uploads, downloads, shares and bulk actions. What has ended stays until it is
 * [dismissed][dismiss], or until [KEPT] later ones have, so that a screen that comes back can say how it went.
 */
class TaskProgress {
  private val current = MutableStateFlow<List<Task>>(emptyList())
  private val lastId = AtomicLong()
  private val jobs = HashMap<Long, Job>()

  /** In the order they began. */
  val tasks: StateFlow<List<Task>> = current.asStateFlow()

  fun begin(kind: TaskKind, total: Int, verb: ActionVerb? = null, name: String? = null): Handle {
    val id = lastId.incrementAndGet()
    current.update { it + Task(id, kind, total, verb, name) }
    return Handle(id)
  }

  fun cancel(id: Long) {
    synchronized(jobs) { jobs[id] }?.cancel()
  }

  fun canCancel(id: Long): Boolean = synchronized(jobs) { id in jobs }

  fun dismiss(id: Long) = current.update { tasks -> tasks.filter { it.id != id || it.isRunning } }

  inner class Handle internal constructor(val id: Long) {
    /** [job] is what [cancel] ends; without one it cannot be. */
    fun endsWith(job: Job) {
      synchronized(jobs) { jobs[id] = job }
      // It may have been quicker.
      if (current.value.none { it.id == id && it.isRunning }) synchronized(jobs) { jobs.remove(id) }
    }

    fun progress(current: Double) = change { it.copy(current = current.coerceIn(0.0, 1.0)) }

    fun done(count: Int = 1) = change { it.copy(done = it.done + count, current = 0.0) }

    fun failed(error: AppError, count: Int = 1) = change { it.copy(failed = it.failed + count, current = 0.0, error = it.error ?: error) }

    fun end(cancelled: Boolean = false) {
      change { it.copy(state = if (cancelled) TaskState.Cancelled else if (it.failed > 0) TaskState.Failed else TaskState.Done, current = 0.0) }
      synchronized(jobs) { jobs.remove(id) }
      current.update { tasks ->
        val ended = tasks.filter { !it.isRunning }
        if (ended.size <= KEPT) tasks else tasks - ended.take(ended.size - KEPT).toSet()
      }
    }

    /** What has ended does not change any more. */
    private fun change(block: (Task) -> Task) = current.update { tasks -> tasks.map { if (it.id == id && it.isRunning) block(it) else it } }
  }

  private companion object {
    const val KEPT = 50
  }
}
