package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.flow.Flow

/** Where the last page ended. Opaque to everyone but the core. */
data class BackupCursor(val createdAt: Long, val row: Long)

/**
 * A device file that may have to be uploaded. [size], [modifiedAt] and [generation] are its version; [sha1] is null until that
 * version is hashed. [previousSha1] is of the version before, which the server may hold.
 */
class BackupItem(
  val row: RowKey,
  val device: DeviceKey,
  val name: String,
  val sha1: ByteArray?,
  val previousSha1: ByteArray?,
  val size: Long,
  val modifiedAt: Long,
  val generation: Long,
  val createdAt: Long,
  val type: DeviceFileType,
  /** Lower case with the dot, of the name it uploads with; empty for none. */
  val extension: String,
  val durationMs: Long?,
  val isFavorite: Boolean,
  val album: DeviceAlbumId,
) {
  val version: FileVersion get() = FileVersion(size, modifiedAt, generation)
}

sealed interface BackupWork {
  /** No complete sync in this session yet. Nothing may be planned: every photo would look missing. */
  data object Checking : BackupWork

  /** [next] is null on the last page. */
  class Page(val items: List<BackupItem>, val next: BackupCursor?) : BackupWork
}

/**
 * Files of the albums selected for backup. [total] = [backedUp] + [inServerTrash] + [waiting] + [unreadable]; [unsupported]
 * and [shared] are outside it. [hashing] are those of [waiting] without a checksum yet. What only the upload journal knows (accepted,
 * resolved duplicates) still counts as waiting here.
 */
data class BackupCounts(
  val total: Int,
  val backedUp: Int,
  val inServerTrash: Int,
  val waiting: Int,
  val hashing: Int,
  val unreadable: Int,
  val unsupported: Int,
  /** Left out because others share them with the user, who chose so ([BackupFacts.skipShared]). */
  val shared: Int = 0,
)

sealed interface BackupSummary {
  data object Checking : BackupSummary

  data class Known(val counts: BackupCounts) : BackupSummary
}

/** How the server has some bytes of the signed-in user's, as far as the last complete sync knows. */
enum class ServerCopy {
  None,
  Untrashed,

  /** In the locked folder: nothing can be asked about it without the PIN. */
  Locked,
  Trashed,
}

/** An asset of the signed-in user's with certain bytes. Null [id] and [ServerCopy.None] go together. */
data class SyncedCopy(val copy: ServerCopy, val id: RemoteId? = null)

/** A synced asset, whoever owns it. */
class SyncedAsset(val id: RemoteId, val owner: RemoteId, val sha1: ByteArray, val isTrashed: Boolean, val isLocked: Boolean)

enum class FileHash { Hashed, Pending, Unreadable }

/**
 * A file of an album selected for backup, whatever the server has. [isShared]: the server has none of the user's own, others share
 * it with them, and they chose to leave such out ([BackupFacts.skipShared]).
 */
class SelectedFile(val item: BackupItem, val copy: ServerCopy, val isSupported: Boolean, val hash: FileHash, val isShared: Boolean = false)

/** Those of the files of the albums selected for backup that a list is about. As [BackupCounts] counts them. */
enum class SelectedPart { All, Waiting, InServerTrash, Unreadable, Unsupported, Shared }

/** [version] null: whatever version it has now. */
class MarkedFile(val key: DeviceKey, val version: FileVersion? = null)

/** What the journal knows and the core does not, to be counted with the core's own: see [BackupFacts.summary]. */
class JournalMarks(val sha1s: List<ByteArray> = emptyList(), val files: List<MarkedFile> = emptyList())

/** What the core counts a [MarkedFile] as. */
enum class FileMark { Other, Waiting, Unreadable }

/** For each of [JournalMarks]: how many files that count as waiting, or as [shared], have these bytes, and what the file counts as. */
class MarkedCounts(val bySha1: List<Int>, val byFile: List<FileMark>, val shared: List<Int> = bySha1.map { 0 })

/**
 * What the core knows that decides about uploads. Not for screens: the uploader joins it with its journal. Everything about the
 * server is as of the last complete sync of the session, and `None` or empty before it.
 */
interface BackupFacts {
  /** Emits at once, and after changes to what the rest of this answers. */
  val changes: Flow<Unit>

  suspend fun work(session: Session, after: BackupCursor?, limit: Int): BackupWork

  suspend fun summary(session: Session): BackupSummary

  /** [summary] together with how many of those waiting the journal knows more about, as of one moment. Null while checking. */
  suspend fun marked(session: Session, marks: JournalMarks): Pair<BackupCounts, MarkedCounts>?

  /** A file of [work], as of now. */
  suspend fun isWork(session: Session, key: DeviceKey): Boolean

  /** Any file that can be read, in whatever album. */
  suspend fun find(key: DeviceKey): BackupItem?

  /** In the order of [sha1s]. */
  suspend fun copies(session: Session, sha1s: List<ByteArray>): List<SyncedCopy>

  /** In the order of [ids]; null for one that was not synced. */
  suspend fun assets(session: Session, ids: List<RemoteId>): List<SyncedAsset?>

  /** Newest first. Ends with a page shorter than [limit]. Empty while checking. */
  suspend fun selected(session: Session, after: BackupCursor?, limit: Int, part: SelectedPart = SelectedPart.All): List<SelectedFile>

  /** Files with any of these bytes, newest first. */
  suspend fun withBytes(session: Session, sha1s: List<ByteArray>): List<SelectedFile>

  /** Of [keys] those that are in the selected albums, newest first. */
  suspend fun files(session: Session, keys: List<DeviceKey>): List<SelectedFile>

  /** The file extensions the server takes, or null for all. */
  suspend fun acceptTypes(account: AccountKey, extensions: Set<String>?)

  /**
   * Whether backup leaves out photos that others already share with the user: those of partners and spaces that show in the user's
   * timeline. Off until they say so. Kept beside the album choices, because it says as they do which photos are backed up.
   */
  fun skipsShared(account: AccountKey): Flow<Boolean>

  suspend fun skipShared(account: AccountKey, skip: Boolean)

  /**
   * Files of the selected albums, hashed, whose exact bytes an asset of the user's own had and which the server keeps no more: the
   * asset is in its trash, or a sync deleted it, and no other asset of the user's has them untrashed. Newest first; null while
   * checking. What the journal knows better is the uploader's to leave out.
   */
  suspend fun deletedOnServer(session: Session): List<DeletedOnServer>? = emptyList()
}
