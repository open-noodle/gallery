package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.flow.Flow

// Device trash mirroring (slice 33, `sync_stream.service.dart`, `LocalSyncService.syncTrashedAssets`): when the user's own photo
// goes to the server's trash, its copies in the backed-up albums of this phone go to the phone's trash; when it comes back out,
// they come back too. Opt-in, Android 12 and later, only with media management access, and only while the app is open, because
// Android takes the request from a screen. Nothing of a partner's or a library's counts.

/** A file this app moved to the phone's trash because the server's trash had its bytes. [sha1]: those bytes. */
class MirroredTrash(val device: DeviceKey, val sha1: ByteArray, val isVideo: Boolean)

/** What the database knows for mirroring, of the signed-in user. Null while a complete sync has not said what the server has. */
interface TrashMirrorFacts {
  /** Files of backed-up albums whose bytes the user's own photo has in the server's trash and in no untrashed form, not yet moved. */
  suspend fun toTrash(session: Session): List<DeletedOnServer>?

  /** Files this app moved to the phone's trash whose bytes the user's own photo has out of the server's trash again. */
  suspend fun toRestore(session: Session): List<MirroredTrash>?

  /** Remembers [photos] as moved to the phone's trash by this app, for the user. */
  suspend fun trashed(session: Session, photos: List<DeletedOnServer>)

  /** Forgets files that came back, or that are in the phone's trash no more. */
  suspend fun forget(files: Collection<DeviceKey>)

  /** Something that may change either list. */
  val changes: Flow<Unit>
}

/** [back]: out of the phone's trash again. [gone]: not in it any more (emptied, or put back by somebody else). */
class Untrashed(val back: Set<DeviceKey> = emptySet(), val gone: Set<DeviceKey> = emptySet())

/** The phone's half, through Android's requests, behind `DeviceDeletionSwitch` like every deletion. */
interface DeviceTrashMirroring {
  /** Each read again first: only files that still have the bytes the server trashed go. Those that went come back. */
  suspend fun trash(photos: List<DeletedOnServer>): Set<DeviceKey>

  suspend fun restore(photos: List<MirroredTrash>): Untrashed
}

/** What has to hold before mirroring runs. */
interface MirrorConditions {
  /** Android 12 (API 31) and later. */
  val isSupported: Boolean

  /** The user's setting, off by default. */
  fun isOn(): Boolean

  /** Media management access (`MANAGE_MEDIA`): without it every move would be a question, so nothing moves. */
  fun mayManageMedia(): Boolean

  /** A screen of the app is shown, from which Android takes the request. */
  fun canAsk(): Boolean
}

/** How the last run ended. [Waiting]: there is work, and the app is not open. */
enum class MirrorState { Off, Unsupported, NoPermission, Checking, Waiting, Done }

data class MirrorRun(val state: MirrorState, val trashed: Int = 0, val restored: Int = 0)
