package de.opennoodle.gallery.core.rest.transfer

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceLibrary
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskRun
import de.opennoodle.gallery.core.api.nameForOthers
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.downloadMedia
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class DownloadResult(
  val done: List<RemoteId>,
  val failed: Map<RemoteId, AppError>,
  val cancelled: List<RemoteId>,
  /** On this phone already. */
  val alreadyHere: Int,
)

/**
 * Originals onto this phone, into `DCIM/Immich`. Each file is a task of its own, which can be cancelled. Its checksum is taken as
 * it comes and stored with it, so it is the server's photo at once and is not backed up again.
 */
class Downloads(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val library: DeviceLibrary,
  private val catalog: DeviceCatalogPort,
  private val tasks: TaskProgressStore,
  atOnce: Int = 3,
) {
  private val slots = Semaphore(atOnce)

  /** Goes on whatever becomes of the caller. */
  fun start(photos: List<AssetDetails>): Deferred<DownloadResult> {
    val session = (sessions.state.value as? SessionState.Active)?.session
    val wanted = photos.filter { it.ref.remote != null }.distinctBy { it.ref.remote }
    val missing = wanted.filter { it.ref.device == null }
    val jobs = missing.associate { it.ref.remote!! to begin(session, it) }
    return scope.async {
      jobs.values.joinAll()
      val ends = jobs.mapValues { (_, job) -> runCatching { job.await() }.exceptionOrNull() }
      DownloadResult(
        ends.filterValues { it == null }.keys.toList(),
        ends.mapNotNull { (id, e) -> if (e == null || e is CancellationException) null else id to errorOf(e) }.toMap(),
        ends.filterValues { it is CancellationException }.keys.toList(),
        wanted.size - missing.size,
      )
    }
  }

  private fun begin(session: Session?, photo: AssetDetails): Deferred<Unit> =
    TaskRun.start(scope, tasks, TaskKind.Download, 1, photo.nameForOthers, ::errorOf) { task ->
      if (session == null) throw AppException(AppError.Unauthorized)
      slots.withPermit { fetch(session, photo, task) }
      task.done()
    }

  private suspend fun fetch(session: Session, photo: AssetDetails, task: TaskRun) {
    val file = library.create(nameOf(photo), null, photo.kind == AssetKind.Video)
    val sha1 = MessageDigest.getInstance("SHA-1")
    var size = 0L
    var published = false
    try {
      val outcome = sessions.run(
        session,
        {
          connection.downloadMedia(
            session, listOf("assets", "${photo.ref.remote}", "original"),
            onProgress = { read, length ->
              size = read
              task.progress(read, length)
            },
          ) { DigestOutputStream(file.open(), sha1) }
        },
      ) {
        // What is published stays, so what belongs to it is not left out by a late cancellation.
        withContext(NonCancellable) {
          val key = file.publish()
          published = true
          catalog.refresh()
          val version = catalog.currentVersion(key)
          if (version != null && version.size == size) catalog.storeChecksum(key, version, sha1.digest())
        }
      }
      if (outcome == Outcome.Dropped) throw AppException(AppError.Unauthorized)
    } finally {
      if (!published) withContext(NonCancellable) { file.discard() }
    }
  }

  private fun nameOf(photo: AssetDetails) = fileName(photo.name) ?: "${photo.ref.remote}"
}

/** A name as a file may have it, and as it may be shown. Null when nothing is left of it. */
internal fun fileName(name: String): String? {
  if (name.all { it == '/' || it == '\\' }) return null
  val ending = name.substringAfterLast('.', "").takeIf { it.length in 1..LONGEST_ENDING && name.length > it.length + 1 }?.let { ".$it" }.orEmpty()
  var stem = ServerText.line(name.removeSuffix(ending))
  // A file system counts bytes.
  while (stem.toByteArray().size > LONGEST_NAME) stem = stem.substring(0, stem.offsetByCodePoints(stem.length, -1))
  return (stem + ServerText.line(ending)).replace('/', '_').replace('\\', '_').trim().takeIf { it.isNotEmpty() && it != "." && it != ".." }
}

private const val LONGEST_ENDING = 10
private const val LONGEST_NAME = 200

/** A failure of the disk is the phone's, and no room on it a reason of its own. */
internal fun errorOf(e: Throwable): AppError = when {
  e is AppException -> e.error
  e is IOException && generateSequence<Throwable>(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() || "No space left" in it.message.orEmpty() } -> AppError.DeviceFull
  else -> AppError.Bug(e)
}
