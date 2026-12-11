package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class TaskKind { Upload, Download, Share, Bulk }

data class TaskId(val kind: TaskKind, val id: String)

sealed interface TaskState {
  data object Waiting : TaskState

  /** [total] is null when it is not known. Both in a unit of the task's own: bytes, or photos. */
  data class Running(val done: Long, val total: Long?) : TaskState

  /** [result] is what it made, where that is one thing. */
  data class Done(val result: RemoteId? = null) : TaskState

  data class Failed(val error: AppError) : TaskState

  data object Cancelled : TaskState
}

/** Something that takes a while and outlives the screen that asked for it. */
data class TaskProgress(val id: TaskId, val label: String, val state: TaskState, val verb: ActionVerb? = null)

/** All of them in one place: uploads somebody asked for, downloads, shares and bulk actions. In memory. */
class TaskProgressStore {
  private val current = MutableStateFlow<Map<TaskId, TaskProgress>>(emptyMap())
  val tasks: StateFlow<Map<TaskId, TaskProgress>> = current.asStateFlow()

  /** The label may be what a server calls something. */
  fun put(task: TaskProgress) = current.update { it + (task.id to task.copy(label = ServerText.line(task.label))) }

  /** Only of a task that is here: what is dismissed does not come back because it goes on. */
  fun move(id: TaskId, state: TaskState) = current.update { tasks -> tasks[id]?.let { tasks + (id to it.copy(state = state)) } ?: tasks }

  fun remove(id: TaskId) = current.update { it - id }

  private val jobs = TaskJobs()

  /** [job] is what [cancel] ends. */
  internal fun cancels(id: TaskId, job: Job) = jobs.put(id, job)

  fun canCancel(id: TaskId): Boolean = jobs[id] != null

  fun cancel(id: TaskId) {
    jobs[id]?.cancel()
  }

  /** At sign-out: what was under way is ended, and what was told of it, file and album names among it, is not the next user's. */
  fun clear() {
    jobs.cancelAll()
    current.value = emptyMap()
  }

  /** Of what [TaskRun]s ended, all but the last [keep]. Uploads are removed by whoever put them. */
  internal fun forget(keep: Int) = current.update { tasks ->
    val ended = tasks.values.filter { it.id.kind != TaskKind.Upload && it.state.hasEnded }
    tasks - ended.dropLast(keep).map { it.id }.toSet()
  }
}
