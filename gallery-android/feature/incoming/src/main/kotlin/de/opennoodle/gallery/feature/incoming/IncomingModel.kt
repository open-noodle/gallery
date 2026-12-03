package de.opennoodle.gallery.feature.incoming

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A copy to upload, as the uploader takes it. [createdAt]: its date where the photo itself says none. */
data class SharedUpload(val path: String, val name: String, val isVideo: Boolean, val createdAt: Long)

/** What became of one upload. */
sealed interface UploadState {
  data object Waiting : UploadState

  /** [fraction] is null while the size is not known. */
  data class Running(val fraction: Float?) : UploadState

  data object Uploaded : UploadState

  data class Failed(val reason: String?) : UploadState

  /** Asked for before the process ended, and no longer waiting, without anybody seeing how it ended. */
  data object Unknown : UploadState

  val isOnItsWay: Boolean get() = this == Waiting || this is Running
}

/** The app's uploader, to these pages. The uploads are its own: they go on when a page is left, and survive the process. */
interface IncomingUploads {
  /** One request per file, into [target] as well; their ids in order. */
  suspend fun request(files: List<SharedUpload>, target: Target?): List<String>

  suspend fun cancel(tasks: List<String>)

  /** Of every upload that was asked for and not seen ending, also of one asked for before a restart. */
  val states: Flow<Map<String, UploadState>>
}

enum class Phase {
  /** Copies are being made. */
  Preparing,

  /** Nothing can be uploaded. */
  Nothing,

  /** Before anything was asked for: a target may be chosen. */
  Choosing,

  Uploading,

  /** Everything asked for has ended, well or not. */
  Over,
}

class IncomingRow(val file: IncomingFile, val upload: UploadState?)

class IncomingState(val batch: Batch, val rows: List<IncomingRow>, val online: Boolean, val mayUpload: Boolean) {
  val uploadable: Int get() = rows.count { it.file.problem == null }
  val uploaded: Int get() = rows.count { it.upload == UploadState.Uploaded }
  val failed: Int get() = rows.count { it.upload is UploadState.Failed }

  val phase: Phase
    get() = when {
      !batch.ready -> Phase.Preparing
      uploadable == 0 -> Phase.Nothing
      rows.any { it.upload?.isOnItsWay == true } -> Phase.Uploading
      rows.any { it.file.problem == null && it.upload == null } -> Phase.Choosing
      else -> Phase.Over
    }
}

internal fun rowsOf(batch: Batch, states: Map<String, UploadState>) = batch.files.map { file ->
  IncomingRow(file, file.task?.let { if (file.uploaded) UploadState.Uploaded else states[it] ?: UploadState.Unknown })
}

/**
 * The page of one batch [id]: what was handed over, what may go, and the uploads of it. Null state: the batch is gone. [mayUpload]:
 * somebody is signed in, and has the phone ([read-only mode][de.opennoodle.gallery.core.model.Policy] says not).
 */
class IncomingModel(
  private val scope: CoroutineScope,
  private val store: BatchStore,
  private val uploads: IncomingUploads,
  private val id: String,
  online: StateFlow<Boolean>,
  mayUpload: StateFlow<Boolean>,
  private val now: () -> Long = System::currentTimeMillis,
  /** Where the disk is read and written: not the main thread. */
  private val disk: CoroutineContext = Dispatchers.IO,
) {
  private val asking = Mutex()
  private val states = uploads.states.stateIn(scope, SharingStarted.Eagerly, emptyMap())
  private val online = online
  private val mayUpload = mayUpload

  val state: StateFlow<IncomingState?> = combine(store.watch(id).flowOn(disk), states, online, mayUpload) { batch, states, isOnline, may ->
    batch?.let { IncomingState(it, rowsOf(it, states), isOnline, may) }
  }.stateIn(scope, SharingStarted.Eagerly, null)

  /** Before anything was asked for. */
  fun choose(target: Target?) = change { now ->
    if (now.batch.files.none { it.task != null }) store.save(now.batch.copy(target = target))
  }

  fun upload() = change { now ->
    if (!now.batch.ready || !now.mayUpload) return@change
    ask(now.batch, now.rows.filter { it.file.problem == null && it.upload == null }.map { it.file })
  }

  /** What failed, once more. */
  fun retry() = change { now ->
    if (!now.mayUpload) return@change
    val failed = now.rows.filter { it.upload is UploadState.Failed }.map { it.file }
    uploads.cancel(failed.mapNotNull { it.task })
    ask(now.batch, failed)
  }

  /** The page is left. What failed is asked for no more; what is on its way goes on, and the keeper takes the rest. */
  fun close() = change { now -> leave(store, uploads, now.batch, states.value) }

  private suspend fun ask(batch: Batch, files: List<IncomingFile>) {
    val there = files.filter { store.fileOf(id, it.index)?.isFile == true }
    if (there.isEmpty()) return
    val asked = uploads.request(
      there.map { SharedUpload(store.fileOf(id, it.index)!!.path, it.name, it.isVideo, it.modifiedAt ?: now()) }, batch.target,
    )
    val tasks = there.map { it.index }.zip(asked).toMap()
    store.save(batch.copy(files = batch.files.map { file -> tasks[file.index]?.let { file.copy(task = it) } ?: file }))
  }

  private fun change(work: suspend (IncomingState) -> Unit) {
    scope.launch {
      asking.withLock {
        withContext(disk) {
          val batch = store.read(id) ?: return@withContext
          work(IncomingState(batch, rowsOf(batch, states.value), online.value, mayUpload.value))
        }
      }
    }
  }
}

/** The page of [batch] was left, however: what failed is asked for no more, and what is on its way goes on alone. */
internal suspend fun leave(store: BatchStore, uploads: IncomingUploads, batch: Batch, states: Map<String, UploadState>) {
  val rows = rowsOf(batch, states)
  uploads.cancel(rows.filter { it.upload is UploadState.Failed }.mapNotNull { it.file.task })
  if (rows.any { it.upload?.isOnItsWay == true }) store.save(batch.copy(closed = true)) else store.delete(batch.id)
}

/**
 * For as long as the process lives, whatever page is open: an uploaded copy is not kept, and a batch whose page was left goes once
 * nothing of it is on its way. What is left after a death goes with [BatchStore.sweep].
 */
class IncomingKeeper(private val scope: CoroutineScope, private val store: BatchStore, private val uploads: IncomingUploads) {
  /** A page of a batch that was shown is not any more: left by back, by another page, or by the end of the session. */
  fun left(id: String) {
    scope.launch { store.read(id)?.let { leave(store, uploads, it, uploads.states.first()) } }
  }

  fun start() {
    scope.launch {
      combine(store.changes, uploads.states) { _, states -> states }.collect { states ->
        for (batch in store.batches()) keep(batch, states)
      }
    }
  }

  private fun keep(batch: Batch, states: Map<String, UploadState>) {
    var files = batch.files
    for (file in batch.files) if (!file.uploaded && file.task != null && states[file.task] == UploadState.Uploaded) {
      store.release(batch.id, file.index)
      files = files.map { if (it.index == file.index) it.copy(uploaded = true) else it }
    }
    val kept = batch.copy(files = files)
    when {
      kept.closed && rowsOf(kept, states).none { it.upload?.isOnItsWay == true } -> store.delete(batch.id)
      kept != batch -> store.save(kept)
    }
  }
}
