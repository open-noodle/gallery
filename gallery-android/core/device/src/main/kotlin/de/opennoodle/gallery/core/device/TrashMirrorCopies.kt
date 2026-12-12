package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.DeviceTrashMirroring
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.MirroredTrash
import de.opennoodle.gallery.core.api.Untrashed
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Takes files out of the phone's trash again. Those that came back come back; [Untrashed.gone] are not in the trash. */
fun interface PhotoRestorer {
  suspend fun restore(files: List<DeviceKey>): Untrashed
}

/**
 * Moves files of this phone to its trash because the server's trash has their bytes, and back (slice 33, mirroring). Behind
 * `DeviceDeletionSwitch` like every deletion. Each file is read again before it goes, as `DeletedOnServerCopies` reads one: it must
 * still have the bytes the server trashed, and still be the same file just before Android is asked.
 */
class TrashMirrorCopies internal constructor(
  types: DeviceFileTypes,
  originals: DeviceOriginals,
  private val remover: PhotoRemover,
  private val restorer: PhotoRestorer,
  private val allowed: Boolean,
  io: CoroutineDispatcher,
  stall: Duration,
) : DeviceTrashMirroring {
  constructor(types: DeviceFileTypes, originals: DeviceOriginals, remover: PhotoRemover, restorer: PhotoRestorer) :
    this(types, originals, remover, restorer, DeviceDeletionSwitch.isOn, FileReader.threads(), 30.seconds)

  val isAllowed: Boolean get() = allowed

  private val files = DeviceCopies(types, originals, io, stall)

  override suspend fun trash(photos: List<DeletedOnServer>): Set<DeviceKey> {
    if (!allowed) return emptySet()
    val sure = LinkedHashMap<DeviceKey, FileStat>()
    for (photo in photos.distinctBy { it.device }) {
      val read = files.readNow(photo.device)
      if (read is Read.Bytes && read.sha1.contentEquals(photo.sha1)) sure[photo.device] = read.stat
    }
    val still = files.stillAsRead(sure, HashMap())
    if (still.isEmpty()) return emptySet()
    return try {
      remover.remove(still, trash = true)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      emptySet()
    }
  }

  override suspend fun restore(photos: List<MirroredTrash>): Untrashed {
    if (!allowed || photos.isEmpty()) return Untrashed()
    return try {
      restorer.restore(photos.map { it.device }.distinct())
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      Untrashed()
    }
  }
}
