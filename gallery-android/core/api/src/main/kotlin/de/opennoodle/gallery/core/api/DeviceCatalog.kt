package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** [Partial]: only the photos the user picked, or only one of photos and videos. */
enum class MediaAccess { None, Partial, Full }

/** [originals]: `ACCESS_MEDIA_LOCATION`. Without it Android hands out other bytes than the file's, so nothing is hashed. */
data class DeviceAccess(val media: MediaAccess, val originals: Boolean) {
  companion object {
    val None = DeviceAccess(MediaAccess.None, false)
  }
}

/** A MediaStore bucket. The same folder has the same id for ever, also after the store was rebuilt. */
@Serializable
data class DeviceAlbumId(val volume: String, val bucketId: String)

enum class AlbumSelection { Selected, None, Excluded }

/**
 * [name] is null for files that lie in no folder. [count] is what can be seen now; an album somebody chose stays listed when
 * it is empty. [mounted] is false while its card is out. [bytes] is the size of what is counted.
 */
data class DeviceAlbum(
  val id: DeviceAlbumId,
  val name: String?,
  val isCamera: Boolean,
  val count: Int,
  val newest: DeviceKey?,
  val newestAt: Long?,
  val selection: AlbumSelection,
  val mounted: Boolean,
  val bytes: Long = 0,
  /** Whether [newest] is a video. */
  val newestIsVideo: Boolean = false,
) {
  /** In the timeline: chosen for backup, or the camera folder unless it is excluded (D14). */
  val isShown: Boolean get() = selection == AlbumSelection.Selected || isCamera && selection != AlbumSelection.Excluded
}

/** What identifies the content of a file, as the media store has it. [generation] only says "look again". */
data class FileVersion(val size: Long, val modifiedAt: Long, val generation: Long)

sealed interface IndexPhase {
  /** Nothing was looked at yet in this process. */
  data object Unknown : IndexPhase

  /** [seen] files of [volume] so far. */
  data class Scanning(val volume: String, val seen: Int) : IndexPhase

  data object UpToDate : IndexPhase

  /** Everything stays as it was when access ended. */
  data object NoAccess : IndexPhase

  /** The store could not be read. What is indexed stays. [volumes] are those that failed. */
  data class Failed(val volumes: Map<String, String>) : IndexPhase
}

/**
 * [completedAt] is when every volume was last read to its end. [skipped] rows have no usable name or folder, or no file behind
 * them (kept in a cloud). [missingVolumes] were here once and are not mounted: their files are kept.
 */
data class IndexStatus(
  val access: DeviceAccess,
  val phase: IndexPhase,
  val completedAt: Long?,
  val skipped: Int,
  val missingVolumes: Set<String>,
)

/** Why a file has no checksum although it was tried. */
enum class HashFailure {
  /** It was written to while it was read. */
  Changing,

  /** The media store lists it and there is no file, as with files kept in a cloud. */
  NotOnDevice,

  /** No bytes came. */
  Stalled,
  Unreadable,
}

enum class HashPhase { SignedOut, NoAccess, NeedsMediaLocation, Running, UpToDate }

/** Files of the albums that show. [waiting] were not hashed yet, [rechecking] are hashed again, [failed] wait for another try. */
data class HashCounts(val hashed: Int, val waiting: Int, val rechecking: Int, val failed: Map<HashFailure, Int>) {
  companion object {
    val None = HashCounts(0, 0, 0, emptyMap())
  }
}

data class HashStatus(val phase: HashPhase, val counts: HashCounts)

/** Albums, files and checksums of this phone. Works without a server and without an account. */
interface DeviceCatalogPort {
  val access: StateFlow<DeviceAccess>
  val index: StateFlow<IndexStatus>
  val hashing: Flow<HashStatus>

  /** Null before anyone signed in. */
  fun albums(account: AccountKey?): Flow<List<DeviceAlbum>>

  suspend fun choose(account: AccountKey, choices: Map<DeviceAlbumId, AlbumSelection>)

  /** Looks at the store now, after permissions changed or photos were picked. Returns when what is visible is indexed. */
  suspend fun refresh()

  /** Files that failed are tried again at once. */
  suspend fun retryFailed()

  // For the uploader.

  /** The version the store has now, re-read. Null when the file is gone. */
  suspend fun currentVersion(key: DeviceKey): FileVersion?

  /**
   * The checksum of a version, read or sent by somebody else than the hasher. Call it before the server can answer with the
   * photo: a server photo continues the row of the file it matches, and one that matches none gets a row of its own. False
   * when the file has changed since.
   */
  suspend fun storeChecksum(key: DeviceKey, version: FileVersion, sha1: ByteArray): Boolean

  /** The server has these bytes of the file. After an edit they are what the new version replaces. */
  suspend fun rememberUploaded(key: DeviceKey, sha1: ByteArray)
}
