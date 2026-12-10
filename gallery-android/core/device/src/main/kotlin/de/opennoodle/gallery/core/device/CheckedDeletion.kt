package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.CheckedCopies
import de.opennoodle.gallery.core.api.CopyCheck
import de.opennoodle.gallery.core.api.CopyDeletion
import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.api.DeviceDeletion
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashJob
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runInterruptible
import java.io.FileNotFoundException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Takes files out of this phone's media store. The system asks the user; those that are gone come back, none when the user declined.
 * [trash]: into the phone's trash, which keeps them for a while, rather than for good.
 */
fun interface PhotoRemover {
  suspend fun remove(files: List<DeviceKey>, trash: Boolean): Set<DeviceKey>
}

/** What kind of file a key is, as the index has it; null for one it does not know or that is not here. */
fun interface DeviceFileTypes {
  suspend fun typeOf(key: DeviceKey): DeviceFileType?
}

/**
 * What lies between a plan and the media store (16d): the switch, and for copies the bytes, read now, and the server, asked now. A
 * checksum of the index, or one of yesterday, proves nothing.
 */
class CheckedDeletion internal constructor(
  private val types: DeviceFileTypes,
  private val originals: DeviceOriginals,
  private val server: CopyCheck,
  private val remover: PhotoRemover,
  private val allowed: Boolean,
  io: CoroutineDispatcher,
  stall: Duration,
) : DeviceDeletion {
  constructor(types: DeviceFileTypes, originals: DeviceOriginals, server: CopyCheck, remover: PhotoRemover) :
    this(types, originals, server, remover, DeviceDeletionSwitch.isOn, FileReader.threads(), 30.seconds)

  private val files = DeviceCopies(types, originals, io, stall)

  override val isAllowed: Boolean get() = allowed

  override suspend fun deleteEverywhere(files: List<DeviceKey>, trash: Boolean): CopyDeletion {
    if (!allowed || files.isEmpty()) return CopyDeletion()
    return removed(files.distinct(), emptyMap(), trash)
  }

  override suspend fun check(copies: List<DeviceKey>): CheckedCopies {
    if (!allowed) return CheckedCopies()
    val sure = LinkedHashMap<DeviceKey, FileStat>()
    val kept = LinkedHashMap<DeviceKey, CopyRefusal>()
    val digests = LinkedHashMap<DeviceKey, ByteArray>()
    for (key in copies.distinct()) {
      when (val read = files.readNow(key)) {
        is Read.Bytes -> {
          digests[key] = read.sha1
          sure[key] = read.stat
        }
        is Read.Refused -> kept[key] = read.reason
      }
    }
    if (digests.isEmpty()) return CheckedCopies(sure, kept)
    for ((key, refusal) in server.refusals(digests)) {
      if (sure.remove(key) != null) kept[key] = refusal
    }
    return CheckedCopies(sure, kept)
  }

  override suspend fun remove(checked: CheckedCopies, trash: Boolean): CopyDeletion {
    if (!allowed || checked.sure.isEmpty()) return CopyDeletion(kept = checked.kept)
    val kept = LinkedHashMap(checked.kept)
    val still = files.stillAsRead(checked.sure, kept)
    if (still.isEmpty()) return CopyDeletion(kept = kept)
    return removed(still, kept, trash)
  }

  private suspend fun removed(keys: List<DeviceKey>, kept: Map<DeviceKey, CopyRefusal>, trash: Boolean): CopyDeletion =
    asked(keys, kept) { remover.remove(keys, trash) }
}

/**
 * What the system did with [keys], asked by [remove]. Those it did not take stay, as unreadable. Nothing taken is the user's
 * no; the system failing is a [CopyDeletion.failure], not that.
 */
internal suspend fun asked(keys: List<DeviceKey>, kept: Map<DeviceKey, CopyRefusal>, remove: suspend () -> Set<DeviceKey>): CopyDeletion {
  val (gone, failure) = try {
    remove() to null
  } catch (e: kotlinx.coroutines.CancellationException) {
    throw e
  } catch (e: Exception) {
    emptySet<DeviceKey>() to e
  }
  val stayed = kept + (keys - gone).filter { it !in kept }.associateWith { CopyRefusal.Unreadable }
  return CopyDeletion(gone, stayed, declined = gone.isEmpty() && failure == null, failure = failure)
}

internal sealed interface Read {
  class Bytes(val sha1: ByteArray, val stat: FileStat) : Read

  class Refused(val reason: CopyRefusal) : Read
}

/** Files of this phone as they are now, read the way the hasher reads them. Shared by both deleters. */
internal class DeviceCopies(private val types: DeviceFileTypes, private val originals: DeviceOriginals, private val io: CoroutineDispatcher, stall: Duration) {
  private val reader = FileReader(originals, io, stall)

  suspend fun readNow(key: DeviceKey): Read {
    val type = types.typeOf(key) ?: return Read.Refused(CopyRefusal.Gone)
    return when (val reading = reader.read(HashJob(0, key, type, NO_VERSION, 0))) {
      is Reading.Digest -> Read.Bytes(reading.sha1, reading.stat)
      is Reading.Failed -> Read.Refused(
        when (reading.reason) {
          HashFailure.Changing -> CopyRefusal.Differs
          HashFailure.NotOnDevice -> CopyRefusal.Gone
          else -> CopyRefusal.Unreadable
        },
      )
      Reading.NotAllowed -> Read.Refused(CopyRefusal.Unreadable)
    }
  }

  /** Of [read], those whose file is still as it was read, looked at again just before the system is asked; the others go to [kept]. */
  suspend fun stillAsRead(read: Map<DeviceKey, FileStat>, kept: MutableMap<DeviceKey, CopyRefusal>): List<DeviceKey> = read.mapNotNull { (key, stat) ->
    val now = try {
      val type = types.typeOf(key) ?: throw FileNotFoundException()
      runInterruptible(io) { originals.open(key, type).use { it.stat() } }
    } catch (_: FileNotFoundException) {
      kept[key] = CopyRefusal.Gone
      return@mapNotNull null
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (_: Exception) {
      kept[key] = CopyRefusal.Unreadable
      return@mapNotNull null
    }
    if (now == stat) key else null.also { kept[key] = CopyRefusal.Differs }
  }

  private companion object {
    val NO_VERSION = FileVersion(0, 0, 0)
  }
}
