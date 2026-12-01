package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class TaskKind { Upload, Download, Share, Bulk }

data class TaskId(val kind: TaskKind, val id: String)

sealed interface TaskState {
  data object Waiting : TaskState

  /** [total] is null when it is not known. */
  data class Running(val done: Long, val total: Long?) : TaskState

  /** [result] is what it made, where that is one thing. */
  data class Done(val result: RemoteId? = null) : TaskState

  data class Failed(val error: AppError) : TaskState

  data object Cancelled : TaskState
}

/** Something that takes a while and outlives the screen that asked for it. */
data class TaskProgress(val id: TaskId, val label: String, val state: TaskState)

/** All of them in one place: uploads somebody asked for, downloads, shares and bulk actions. In memory. */
class TaskProgressStore {
  private val current = MutableStateFlow<Map<TaskId, TaskProgress>>(emptyMap())
  val tasks: StateFlow<Map<TaskId, TaskProgress>> = current.asStateFlow()

  fun put(task: TaskProgress) = current.update { it + (task.id to task) }

  /** Only of a task that is here: what is dismissed does not come back because it goes on. */
  fun move(id: TaskId, state: TaskState) = current.update { tasks -> tasks[id]?.let { tasks + (id to it.copy(state = state)) } ?: tasks }

  fun remove(id: TaskId) = current.update { it - id }
}
