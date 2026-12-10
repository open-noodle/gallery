package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey

/**
 * Whether anything but the photos the server deleted may be deleted from this phone (16d): the three ways of Delete, Remove from
 * this phone, and the phone's copies of locked photos. One constant for the whole app. Turned on by the owner on 2026-12-06, ahead of
 * slice 11 and unlike iOS, where it stays off. Every deletion still goes through Android's own question, and a copy that the server
 * is said to have is read and hashed again and the server asked again just before it goes. `DeviceDeletionRuleTest` holds that
 * nothing reaches the media store's deletion around it, except [DeletedOnServer] photos through their own allowance.
 */
object DeviceDeletionSwitch {
  val isOn: Boolean = true
}

/** Why a copy on this phone stays. */
enum class CopyRefusal {
  /** Changed since it was read, or not what the server has. */
  Differs,

  /** The server does not have it, has it only in its trash, or could not say. */
  NotOnServer,
  Gone,
  Unreadable,
}

/**
 * What became of copies on this phone. [declined]: the user said no to the system's question. [failure]: the system failed to ask
 * or to delete (a permission taken away meanwhile, a media store that went away); nothing was deleted, and it is no answer of the
 * user's.
 */
class CopyDeletion(
  val deleted: Set<DeviceKey> = emptySet(),
  val kept: Map<DeviceKey, CopyRefusal> = emptyMap(),
  val declined: Boolean = false,
  val failure: Throwable? = null,
)

/** [sure] are safe on the server as of the file they were read from (its size and times); [kept] stay, and why. */
class CheckedCopies(val sure: Map<DeviceKey, FileStat> = emptyMap(), val kept: Map<DeviceKey, CopyRefusal> = emptyMap())

/**
 * Deletes files of this phone. Only [DeviceDeletion.Off] where [DeviceDeletionSwitch] is off. The system asks the user every time;
 * those that are gone come back, none when the user declined.
 */
interface DeviceDeletion {
  val isAllowed: Boolean

  /** The user was told they go everywhere, so no copy has to stay anywhere. [trash]: into the phone's trash. */
  suspend fun deleteEverywhere(files: List<DeviceKey>, trash: Boolean = true): CopyDeletion

  /** Which of [copies] the server has byte for byte, as their bytes read now and the server asked now (33.4). */
  suspend fun check(copies: List<DeviceKey>): CheckedCopies

  /** Those of [checked] that are still as they were read. */
  suspend fun remove(checked: CheckedCopies, trash: Boolean = true): CopyDeletion

  data object Off : DeviceDeletion {
    override val isAllowed get() = false
    override suspend fun deleteEverywhere(files: List<DeviceKey>, trash: Boolean) = CopyDeletion()
    override suspend fun check(copies: List<DeviceKey>) = CheckedCopies()
    override suspend fun remove(checked: CheckedCopies, trash: Boolean) = CopyDeletion(kept = checked.kept)
  }
}

/** Whether the server has these bytes now, of the user's, in a photo that is not in its trash. Unasked: [CopyRefusal.NotOnServer]. */
fun interface CopyCheck {
  suspend fun refusals(copies: Map<DeviceKey, ByteArray>): Map<DeviceKey, CopyRefusal>
}

// Photos deleted on the server that are still on this phone (owner, 2026-12-06, as on iOS): the backup screen offers to delete them
// here too, all at once or some of them, through the system's question; or to keep them here and off the server.

/**
 * A photo of this phone whose exact bytes the server had in an asset of the user's own, and which that asset no longer keeps: it is in
 * the server's trash, or a sync said the server deleted it. Never one the server never had, never one it still has untrashed in any
 * form (timeline, archive, locked folder), never one of a partner or a library.
 */
class DeletedOnServer(
  val device: DeviceKey,
  val row: RowKey,
  val name: String,
  val createdAt: Long,
  /** The bytes the server had: what the photo must still be to be deleted. */
  val sha1: ByteArray,
  val isVideo: Boolean,
  /** In the server's trash; false: deleted there for good. */
  val isInTrash: Boolean,
)

/**
 * Deletes from this phone what the server deleted, and nothing else: it takes only what was offered as [DeletedOnServer]. Each is
 * read again first and must still be the bytes the server had; the system then asks the user.
 */
fun interface DeletedOnServerRemoval {
  suspend fun remove(photos: List<DeletedOnServer>): CopyDeletion

  companion object {
    /** Where the app has none: nothing is deleted. */
    val None = DeletedOnServerRemoval { photos -> CopyDeletion(kept = photos.associate { it.device to CopyRefusal.Unreadable }) }
  }
}
