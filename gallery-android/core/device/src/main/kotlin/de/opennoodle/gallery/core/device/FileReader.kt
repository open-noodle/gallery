package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashJob
import de.opennoodle.gallery.core.api.OriginalsNotAllowedException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

internal sealed interface Reading {
  /** [stat] held from before the first byte to after the last. */
  class Digest(val sha1: ByteArray, val stat: FileStat) : Reading

  class Failed(val reason: HashFailure) : Reading

  data object NotAllowed : Reading
}

/** Reads whole files, and does not wait for ever for one that gives no bytes. */
internal class FileReader(private val originals: DeviceOriginals, io: CoroutineDispatcher, private val stall: Duration) {
  /** Not the caller's: a thread stuck in a read cannot be interrupted, only left behind. */
  private val scope = CoroutineScope(SupervisorJob() + io)
  private val stuck = MutableStateFlow(0)

  @OptIn(ExperimentalCoroutinesApi::class)
  suspend fun read(job: HashJob): Reading {
    // Whatever keeps that many threads is not one file's fault.
    stuck.first { it < MAX_STUCK }
    val progress = AtomicLong()
    val task = scope.async { runCatching { digest(job, progress) { stopped() } }.getOrElse(::reading) }
    try {
      while (true) {
        val before = progress.get()
        val result = select<Reading?> {
          task.onAwait { it }
          onTimeout(stall) { null }
        }
        if (result != null) return result
        if (progress.get() == before) {
          stuck.update { it + 1 }
          task.invokeOnCompletion { stuck.update { it - 1 } }
          return Reading.Failed(HashFailure.Stalled)
        }
      }
    } finally {
      task.cancel()
    }
  }

  private fun reading(e: Throwable): Reading = when (e) {
    is OriginalsNotAllowedException -> Reading.NotAllowed
    is FileNotFoundException -> Reading.Failed(HashFailure.NotOnDevice)
    else -> Reading.Failed(HashFailure.Unreadable)
  }

  private fun CoroutineScope.stopped() = !isActive

  private inline fun digest(job: HashJob, progress: AtomicLong, stopped: () -> Boolean): Reading = originals.open(job.key, job.type).use { file ->
    val before = file.stat()
    val digest = MessageDigest.getInstance("SHA-1")
    val buffer = ByteArray(BUFFER)
    var size = 0L
    while (true) {
      if (stopped()) return Reading.Failed(HashFailure.Stalled)
      val count = file.input.read(buffer)
      if (count < 0) break
      digest.update(buffer, 0, count)
      size += count
      progress.incrementAndGet()
    }
    val after = file.stat()
    when {
      before != after || size != after.size -> Reading.Failed(HashFailure.Changing)
      // No photo is that: the server refuses it, and its checksum would be that of every other empty file.
      size == 0L -> Reading.Failed(HashFailure.Unreadable)
      else -> Reading.Digest(digest.digest(), after)
    }
  }

  companion object {
    private const val BUFFER = 64 * 1024
    private const val MAX_STUCK = 8

    /** Apart from everyone else's: files that hang must not take the threads of the rest of the app. */
    fun threads(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(MAX_STUCK + 4)
  }
}
