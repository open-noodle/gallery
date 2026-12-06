package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.CopyDeletion
import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.DeletedOnServerRemoval
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// The one deletion that does not ask `DeviceDeletionSwitch` (owner, 2026-12-06, as on iOS): it deletes only photos the server itself
// deleted (`DeletedOnServer`, which the backup screen lists), only when the user pressed Delete for them, and only through the
// system's own question, which the user may decline. Before that each photo is read again, as `CheckedDeletion` reads a copy (the same
// code): it must still be the bytes the server had, and still the same file just before the system is asked. What fails either check
// stays and is said to have stayed.

/**
 * The photos that passed [DeletedOnServerCopies]' checks after the user asked: the remover's only proof that it may delete them
 * whatever the switch says. Made in this file alone (`DeviceDeletionRuleTest` holds that).
 */
class DeletedOnServerAllowance internal constructor(val photos: List<DeviceKey>)

/** Takes the photos of an allowance out of the media store, into the phone's trash. The system asks; none come back when declined. */
fun interface DeletedOnServerRemover {
  suspend fun remove(allowance: DeletedOnServerAllowance): Set<DeviceKey>
}

/** Deletes from this phone what the server deleted, and nothing else. */
class DeletedOnServerCopies internal constructor(
  types: DeviceFileTypes,
  originals: DeviceOriginals,
  private val remover: DeletedOnServerRemover,
  io: CoroutineDispatcher,
  stall: Duration,
) : DeletedOnServerRemoval {
  constructor(types: DeviceFileTypes, originals: DeviceOriginals, remover: DeletedOnServerRemover) :
    this(types, originals, remover, FileReader.threads(), 30.seconds)

  private val files = DeviceCopies(types, originals, io, stall)

  override suspend fun remove(photos: List<DeletedOnServer>): CopyDeletion {
    val offered = LinkedHashMap<DeviceKey, DeletedOnServer>()
    for (photo in photos) offered.putIfAbsent(photo.device, photo)
    if (offered.isEmpty()) return CopyDeletion()
    val kept = LinkedHashMap<DeviceKey, CopyRefusal>()
    val sure = LinkedHashMap<DeviceKey, FileStat>()
    for ((key, offer) in offered) {
      when (val read = files.readNow(key)) {
        // The bytes the server had, read now.
        is Read.Bytes -> if (read.sha1.contentEquals(offer.sha1)) sure[key] = read.stat else kept[key] = CopyRefusal.Differs
        is Read.Refused -> kept[key] = read.reason
      }
    }
    val checked = files.stillAsRead(sure, kept)
    if (checked.isEmpty()) return CopyDeletion(kept = kept)
    val gone = try {
      remover.remove(DeletedOnServerAllowance(checked))
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      emptySet()
    }
    return CopyDeletion(gone, kept, declined = gone.isEmpty())
  }
}
