package de.opennoodle.gallery.feature.create

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Creation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * Saved creations the server was not told of yet: their file may go up hours later, long after the page is gone. They are
 * remembered with the file's checksum, by which the server finds the photo whoever uploaded it and whenever. Until then they are
 * not suggested again. One of these for the account, in a [file] that is cleared with it.
 */
class SavedCreations(private val file: File, private val io: CoroutineDispatcher = Dispatchers.IO) {
  /** [original] is what the photo is stacked with: a creation of one photo only. */
  internal data class Entry(val creation: RemoteId, val original: RemoteId?, val checksum: String, val at: Instant) {
    /** "creation original checksum time", with "-" for no original. */
    val line get() = "$creation ${original ?: "-"} $checksum ${at.epochSecond}"

    companion object {
      fun of(creation: Creation, jpeg: ByteArray, at: Instant): Entry {
        val sha1 = MessageDigest.getInstance("SHA-1").digest(jpeg)
        return Entry(creation.id, creation.picture.photos.singleOrNull()?.id, Base64.getEncoder().encodeToString(sha1), at)
      }

      fun of(line: String): Entry? {
        val parts = line.split(' ').takeIf { it.size == 4 } ?: return null
        val creation = RemoteId.parse(parts[0]) ?: return null
        val at = parts[3].toLongOrNull() ?: return null
        return Entry(creation, RemoteId.parse(parts[1]), parts[2], Instant.ofEpochSecond(at))
      }
    }
  }

  internal data class Settled(val photo: RemoteId, val isStacked: Boolean)

  private val lock = Mutex()

  internal suspend fun ids(): Set<RemoteId> = change { it }.mapTo(HashSet()) { it.creation }

  internal suspend fun add(entry: Entry) {
    change { entries -> entries.filter { it.creation != entry.creation } + entry }
  }

  /** Those of before, as far as their files went up since. */
  internal suspend fun settle(ports: CreationPorts, now: Instant) {
    for (entry in change { entries -> entries.filter { Duration.between(it.at, now) < KEPT } }) {
      try {
        settle(entry, ports)
      } catch (_: AppException) {
        // Nothing more is to be learnt of a server that is away.
        return
      }
    }
  }

  /** Null while the server does not have the photo. What it could not be told now stays for the next time; what it refuses does not. */
  internal suspend fun settle(entry: Entry, ports: CreationPorts): Settled? {
    val photo = ports.creations.photo(Base64.getDecoder().decode(entry.checksum)) ?: return null
    return try {
      unlessRefused { ports.creations.saved(entry.creation, photo) }
      val isStacked = entry.original?.let { original -> unlessRefused { ports.stack(original, photo) } } ?: false
      change { entries -> entries.filter { it.creation != entry.creation } }
      Settled(photo, isStacked)
    } catch (_: AppException) {
      Settled(photo, isStacked = false)
    }
  }

  /** False when the server said no, which it will say again. */
  private suspend fun unlessRefused(call: suspend () -> Unit): Boolean = try {
    call()
    true
  } catch (e: AppException) {
    when (e.error) {
      AppError.Gone, AppError.Forbidden, AppError.Unsupported, is AppError.Validation -> false
      else -> throw e
    }
  }

  /** What there is after it. */
  private suspend fun change(edit: (List<Entry>) -> List<Entry>): List<Entry> = lock.withLock {
    withContext(io) {
      val before = try {
        file.readLines().mapNotNull(Entry::of)
      } catch (_: IOException) {
        emptyList()
      }
      edit(before).also { if (it != before) write(it) }
    }
  }

  /** The old file or the new one, never a part. */
  private fun write(entries: List<Entry>) {
    try {
      if (entries.isEmpty()) {
        file.delete()
        return
      }
      file.parentFile?.mkdirs()
      val next = File(file.path + ".new")
      next.writeText(entries.joinToString("\n") { it.line })
      Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: IOException) {
      // A full phone: the photo is theirs all the same, only the suggestion may come once more.
    }
  }

  private companion object {
    /** An upload that did not go up in this time is not going to: it may be suggested again. */
    val KEPT: Duration = Duration.ofDays(30)
  }
}
