package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.feature.create.CollageOutcome
import de.opennoodle.gallery.feature.incoming.IncomingUploads
import de.opennoodle.gallery.feature.incoming.SharedUpload
import de.opennoodle.gallery.feature.incoming.UploadState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * Saved collages on their way to the server: files of nobody but this app, uploaded by the one uploader as those are that were
 * shared into it. Each lies in a folder of its own in [root], beside the name of its upload, until that was seen to succeed. One
 * that failed after its page was told it waits is tried again when the app starts next.
 */
class CollageUploads(
  private val root: File,
  private val scope: CoroutineScope,
  private val uploads: IncomingUploads,
  private val isOnline: () -> Boolean,
  private val now: () -> Long = System::currentTimeMillis,
  private val io: CoroutineDispatcher = Dispatchers.IO,
) {
  /** Once this returns, the photo is on the server, or safe here until it is. Throws when it is neither. */
  suspend fun save(file: ByteArray, name: String): CollageOutcome {
    val folder = root.resolve(UUID.randomUUID().toString())
    val task = try {
      withContext(io) {
        if (!folder.mkdirs()) throw AppException(AppError.DeviceFull)
        folder.resolve(name).writeBytes(file)
      }
      request(folder) ?: throw AppException(AppError.Unauthorized)
    } catch (e: Throwable) {
      folder.deleteRecursively()
      throw e
    }
    val end = watch(folder, task)
    return when (withTimeoutOrNull(if (isOnline()) PATIENCE else NO_PATIENCE) { end.await() }) {
      null -> CollageOutcome.Waiting
      UploadState.Uploaded -> CollageOutcome.Uploaded
      else -> {
        // Its page says so, and has the collage still: it is saved anew from there.
        uploads.cancel(listOf(task))
        withContext(io) { folder.deleteRecursively() }
        throw AppException(AppError.Unreachable)
      }
    }
  }

  /** After a start, once somebody is signed in. */
  fun start(): Job = scope.launch(io) {
    val folders = folders()
    if (folders.isEmpty()) return@launch
    val states = uploads.states.first()
    for (folder in folders) {
      val task = folder.resolve(TASK).takeIf { it.isFile }?.readText()
      val state = task?.let(states::get)
      when {
        task != null && state?.isOnItsWay == true -> watch(folder, task)
        now() - folder.lastModified() > KEPT.inWholeMilliseconds || photoIn(folder) == null -> folder.deleteRecursively()
        task == null || state is UploadState.Failed -> {
          if (task != null) uploads.cancel(listOf(task))
          request(folder)?.let { watch(folder, it) }
        }
        // It may have ended unseen, or is not known yet: it is kept a while rather than lost.
        else -> watch(folder, task)
      }
    }
  }

  /** The account they are of has ended here. */
  fun clear() {
    root.deleteRecursively()
  }

  private fun folders(): List<File> = root.listFiles { file -> file.isDirectory }.orEmpty().toList()

  private fun photoIn(folder: File): File? = folder.listFiles { file -> file.name != TASK }?.singleOrNull()

  /** Null when nobody is signed in. */
  private suspend fun request(folder: File): String? {
    val photo = withContext(io) { photoIn(folder) } ?: return null
    val task = uploads.request(listOf(SharedUpload(photo.path, photo.name, isVideo = false, createdAt = photo.lastModified())), null).singleOrNull() ?: return null
    withContext(io) { folder.resolve(TASK).writeText(task) }
    return task
  }

  private fun watch(folder: File, task: String): Deferred<UploadState> = scope.async(io) {
    var isKnown = false
    val end = uploads.states.map { it[task] }.first { state ->
      if (state != null) isKnown = true
      if (state == null) isKnown else !state.isOnItsWay
    }
    // Known and then not any more: it was cancelled.
    if (end == null || end == UploadState.Uploaded) folder.deleteRecursively()
    end ?: UploadState.Unknown
  }

  private companion object {
    const val TASK = "task"
    val PATIENCE = 12.seconds
    val NO_PATIENCE = 1.seconds
    val KEPT = 30.days
  }
}
