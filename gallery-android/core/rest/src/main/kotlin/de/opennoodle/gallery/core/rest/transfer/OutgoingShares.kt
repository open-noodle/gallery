package de.opennoodle.gallery.core.rest.transfer

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.SharedFile
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskRun
import de.opennoodle.gallery.core.api.nameForOthers
import de.opennoodle.gallery.core.http.MediaHead
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.downloadMedia
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.SessionState
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/** [files] in the order of the photos, under names of which no two are the same. */
class PreparedShare(val files: List<SharedFile>, val failed: Int, val error: AppError?, private val folder: File?) {
  /** The other app is known to have what it needs. Else the copies go at the next start. */
  suspend fun release() = withContext(Dispatchers.IO) {
    folder?.deleteRecursively()
    Unit
  }
}

/**
 * Gets photos ready for another app: the phone's own files as they are, the rest as copies in [folder]. Cancelling the job deletes
 * what it has got so far.
 *
 * When the other app has read them nobody says, so copies that were handed out stay until the app is started again
 * ([clearLeftovers]), or until they are a day old.
 */
class OutgoingShares(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val folder: File,
  private val tasks: TaskProgressStore,
  private val now: () -> Long = System::currentTimeMillis,
) {
  private val own = ConcurrentHashMap.newKeySet<String>()

  /** Of a process that is no more. */
  /** At the end of a session: what was got ready for another app was the account's, also what it is still reading. */
  suspend fun clearAll() = withContext(Dispatchers.IO) {
    folder.listFiles().orEmpty().forEach { it.deleteRecursively() }
  }

  suspend fun clearLeftovers() = withContext(Dispatchers.IO) {
    folder.listFiles().orEmpty().forEach { if (it.name !in own) it.deleteRecursively() }
  }

  /** [onTask] is told which of [TaskProgressStore.tasks] it is. */
  fun prepare(photos: List<AssetDetails>, quality: ShareQuality, onTask: (TaskId) -> Unit = {}): Deferred<PreparedShare> =
    TaskRun.start(scope, tasks, TaskKind.Share, photos.size, photos.singleOrNull()?.nameForOthers.orEmpty(), ::errorOf, onTask) { task ->
      withContext(Dispatchers.IO) { prepare(photos, quality, task) }
    }

  private suspend fun prepare(photos: List<AssetDetails>, quality: ShareQuality, task: TaskRun): PreparedShare {
    dropOld()
    val here = File(folder, "${UUID.randomUUID()}")
    own += here.name
    val found = ArrayList<SharedFile>()
    var failed = 0
    var error: AppError? = null
    try {
      for ((i, photo) in photos.withIndex()) {
        try {
          found += get(photo, quality, File(here, "$i"), task)
          task.done()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          failed++
          val reason = errorOf(e)
          error = error ?: reason
          task.failed(reason)
        }
      }
      val files = withDistinctNames(found, here)
      return PreparedShare(files, failed, error, here)
    } catch (e: Throwable) {
      withContext(NonCancellable) { here.deleteRecursively() }
      throw e
    }
  }

  private suspend fun get(photo: AssetDetails, quality: ShareQuality, into: File, task: TaskRun): SharedFile {
    if (quality == ShareQuality.Preview && photo.kind != AssetKind.Video && photo.ref.remote != null) {
      try {
        return copy(photo, listOf("thumbnail"), listOf("size" to "preview", "edited" to "${photo.isEdited}"), into, task) { type -> previewName(photo, type) }
      } catch (e: AppException) {
        // The phone's own file is better than nothing, unless it is not what the photo looks like now.
        if (photo.isEdited || photo.ref.device == null) throw e
      }
    }
    val device = photo.ref.device
    if (device != null && !photo.isEdited || photo.ref.remote == null) {
      return SharedFile.OnDevice(device ?: throw AppException(AppError.Gone), photo.kind == AssetKind.Video, originalName(photo))
    }
    return copy(photo, listOf("original"), listOf("edited" to "${photo.isEdited}"), into, task) { originalName(photo) }
  }

  private suspend fun copy(
    photo: AssetDetails, what: List<String>, query: List<Pair<String, String>>, into: File, task: TaskRun, name: (type: String?) -> String,
  ): SharedFile {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: throw AppException(AppError.Unauthorized)
    into.mkdirs()
    val part = File(into, "part")
    var got: MediaHead? = null
    sessions.run(
      session,
      {
        connection.downloadMedia(
          session, listOf("assets", "${photo.ref.remote}") + what, query,
          onProgress = task::progress,
        ) { part.outputStream() }
      },
    ) { got = it }
    val head = got ?: throw AppException(AppError.Unauthorized)
    val file = File(into, name(head.contentType))
    if (!part.renameTo(file)) throw IOException("a file could not be kept")
    return SharedFile.Copy(file, head.contentType)
  }

  /** Receivers go by the name, and some keep one file of each. The phone's own cannot be renamed, so theirs are taken first. */
  private fun withDistinctNames(files: List<SharedFile>, here: File): List<SharedFile> {
    val taken = files.filterIsInstance<SharedFile.OnDevice>().mapTo(HashSet()) { it.name }
    return files.map { shared ->
      if (shared !is SharedFile.Copy) return@map shared
      var name = shared.name
      var number = 0
      while (!taken.add(name)) name = numbered(shared.name, ++number)
      val file = File(here, name)
      if (!shared.file.renameTo(file)) throw IOException("a file could not be kept")
      shared.file.parentFile?.delete()
      shared.copy(file = file)
    }
  }

  private fun dropOld() = folder.listFiles().orEmpty().filter { now() - it.lastModified() > DAY }.forEach { it.deleteRecursively() }

  private fun numbered(name: String, number: Int) = "${stem(name)} ($number)${name.removePrefix(stem(name))}"

  private fun stem(name: String) = name.lastIndexOf('.').let { if (it > 0) name.substring(0, it) else name }

  private fun fallback(photo: AssetDetails) = "${photo.ref.remote ?: photo.ref.device?.id ?: "photo"}"

  private fun originalName(photo: AssetDetails) = fileName(photo.name) ?: fallback(photo)

  private fun previewName(photo: AssetDetails, type: String?): String {
    val name = fileName(photo.name).orEmpty()
    val ending = if (type == "image/webp") "webp" else "jpg"
    return "${stem(name).ifBlank { fallback(photo) }}-preview.$ending"
  }

  private companion object {
    const val DAY = 24 * 60 * 60_000L
  }
}
