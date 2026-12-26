package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream

// Between the parts of the core: core:media reads the phone, core:device decides, core:db keeps. No screen uses these.

enum class DeviceFileType { Image, Video }

enum class PlaybackStyle { Unknown, Image, Video, ImageAnimated, LivePhoto }

/**
 * A row of the media store, with its values settled. [isPresent] is false when there is no file behind it. Of two files with
 * the same [bucketId] and [name] on one volume, only one can exist.
 */
data class DeviceFile(
  val id: Long,
  val bucketId: String,
  val bucketName: String?,
  val isCamera: Boolean,
  val name: String,
  /** Lower case with the dot, of the name it uploads with; empty for none. */
  val extension: String,
  val type: DeviceFileType,
  val style: PlaybackStyle,
  val version: FileVersion,
  val createdAt: Long,
  val width: Int?,
  val height: Int?,
  val durationMs: Long?,
  val orientation: Int,
  val isFavorite: Boolean,
  val isPresent: Boolean = true,
)

/** The store of a volume up to which everything is indexed. Generations are only comparable within one [version]. */
data class Checkpoint(val version: String, val generation: Long)

/** A pass over a whole volume that has not ended. Ids from [before] up are done; [start] was read before the first of them. */
data class Pass(val start: Checkpoint, val before: Long)

class HashJob(val row: Long, val key: DeviceKey, val type: DeviceFileType, val version: FileVersion, val attempts: Int)

sealed interface HashResult {
  class Hashed(val sha1: ByteArray) : HashResult

  /** [retryAt] is when it may be tried again; [giveUp] shows it as unreadable until then. */
  class Failed(val reason: HashFailure, val retryAt: Long, val giveUp: Boolean) : HashResult
}

/** The device tables. Each call that writes is one transaction. */
interface DeviceIndexStore {
  suspend fun checkpoint(volume: String): Checkpoint?

  suspend fun pass(volume: String): Pass?

  /**
   * Stores or updates [files] of a store [version], and with them how far [pass] has come.
   *
   * A file not known by its id takes over the row of another version of the store that has its folder and name; what is still
   * the same file then keeps its checksum. Files that are not present update what is known and add nothing.
   */
  suspend fun put(volume: String, version: String, files: List<DeviceFile>, pass: Pass? = null)

  /** Media ids of what is indexed and available, ascending. */
  suspend fun available(volume: String, version: String): LongArray

  /**
   * The end of a scan that read everything. [visible] are all ids there are, ascending. Under [MediaAccess.Full] what is not
   * among them is deleted, otherwise it is only marked unavailable. Stores the checkpoint and drops the pass.
   */
  suspend fun finish(volume: String, checkpoint: Checkpoint, visible: LongArray, access: MediaAccess)

  /** Returns the volumes that have files here and are not among [mounted]. */
  suspend fun setMounted(mounted: Set<String>): Set<String>

  /** Moves photos to the day they were taken on in the current time zone. */
  suspend fun refreshDays()

  fun albums(account: AccountKey?): Flow<List<DeviceAlbum>>

  suspend fun choose(account: AccountKey, choices: Map<DeviceAlbumId, AlbumSelection>)

  /** Files of albums that show for [account], the newest first, rechecks last, without [except] and what must wait past [now]. */
  suspend fun hashQueue(account: AccountKey, now: Long, limit: Int, except: Set<Long>): List<HashJob>

  /** When the next failed file may be tried again. */
  suspend fun nextRetry(account: AccountKey): Long?

  /** Emits at once and after every change to what there is to hash. */
  fun hashCounts(account: AccountKey): Flow<HashCounts>

  /** Ignores results for a version that is not the stored one any more. */
  suspend fun storeHashes(results: List<Pair<HashJob, HashResult>>)

  suspend fun retryFailed()

  suspend fun storeChecksum(key: DeviceKey, version: FileVersion, sha1: ByteArray): Boolean

  suspend fun rememberUploaded(key: DeviceKey, sha1: ByteArray)
}

/** Size and time of an open file, to the nanosecond, from the file system and not from the media store. */
data class FileStat(val size: Long, val modifiedNanos: Long, val changedNanos: Long)

/** An open original. Every byte of the file, location included, and never converted. */
interface OriginalFile : AutoCloseable {
  val input: InputStream

  fun stat(): FileStat
}

/** Opening failed for everything, not for this file. */
class OriginalsNotAllowedException(cause: Throwable? = null) : Exception(cause)

/** The one way to read a file that is hashed or uploaded: the two must see the same bytes. */
fun interface DeviceOriginals {
  /**
   * @throws OriginalsNotAllowedException without the permission to read photos with their location
   * @throws java.io.FileNotFoundException when there is no such file, or the store was rebuilt and the id is another file's
   * @throws java.io.IOException
   */
  fun open(key: DeviceKey, type: DeviceFileType): OriginalFile
}

/** A row as the media store has it. Times are seconds, except [dateTaken]. */
data class MediaRow(
  val id: Long,
  val path: String?,
  val name: String?,
  val relativePath: String?,
  val bucketId: String?,
  val bucketName: String?,
  val isVideo: Boolean,
  val style: PlaybackStyle,
  val size: Long?,
  val dateTaken: Long?,
  val dateAdded: Long?,
  val dateModified: Long?,
  val generation: Long,
  val width: Int?,
  val height: Int?,
  val durationMs: Long?,
  val orientation: Int?,
  val isFavorite: Boolean,
  /** Whether there is a file at [path]. */
  val exists: Boolean,
  /** The package of the app that saved it. Null when the store does not know, and for apps this one may not see. */
  val owner: String? = null,
)

/** Which rows, always by descending id: the newest photos come first. */
sealed interface RowQuery {
  data class Before(val id: Long, val limit: Int) : RowQuery

  /** Added or changed after [generation]. */
  data class ChangedSince(val generation: Long, val before: Long, val limit: Int) : RowQuery

  data class Ids(val ids: List<Long>) : RowQuery
}

/** The store could not be read, or not to its end. Never an answer. */
class MediaReadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The media store, photos and videos only, without pending and trashed ones. Everything but [access] may throw [MediaReadException]. */
interface MediaSource {
  fun access(): DeviceAccess

  /** The volumes that are mounted. */
  suspend fun volumes(): Set<String>

  suspend fun head(volume: String): Checkpoint

  suspend fun rows(volume: String, query: RowQuery): List<MediaRow>

  /** All of them, ascending. */
  suspend fun ids(volume: String): LongArray
}

/** What the system tells the app about itself and the phone. */
interface DeviceSignals {
  /** A screen of the app is visible. */
  val foreground: StateFlow<Boolean>

  /** A screen came to the front again: from the background, or from a dialog of the system, where permissions change. */
  val resumes: Flow<Unit>

  /**
   * The media store or the mounted volumes changed. Watches while it is collected, and says so first: whoever looks then misses
   * nothing that happened before.
   */
  val changes: Flow<Unit>

  val screenOn: StateFlow<Boolean>
}
