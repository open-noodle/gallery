package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceIndexStore
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.MediaRow
import de.opennoodle.gallery.core.api.MediaSource
import de.opennoodle.gallery.core.api.Pass
import de.opennoodle.gallery.core.api.RowQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In [ScanResult.failed]: not one volume but all. */
internal const val WHOLE = "*"

/** [failed] says why, by volume; the others were read to their end. [skipped] rows could not be used. */
data class ScanResult(val access: DeviceAccess, val failed: Map<String, String>, val skipped: Int, val missing: Set<String>) {
  val isComplete: Boolean get() = access.media != MediaAccess.None && failed.isEmpty()
}

/**
 * Brings the index to what the media store has (4.5, device index).
 *
 * A scan of a volume reads the store's version and generation, then what changed (or everything, when the version is another
 * one), then the ids of all there is; what is there and not indexed is read too, and only then, if nothing about the volume has
 * changed meanwhile, what is indexed and not there goes, in the transaction that stores the generation read first. Whatever goes
 * wrong on the way leaves the checkpoint where it was and deletes nothing.
 */
class DeviceScanner(
  private val source: MediaSource,
  private val store: DeviceIndexStore,
  private val page: Int = 1_000,
  private val onProgress: (volume: String, seen: Int) -> Unit = { _, _ -> },
) {
  private val scanning = Mutex()
  private val skipped = HashMap<String, Int>()

  suspend fun scan(): ScanResult = scanning.withLock {
    val access = source.access()
    if (access.media == MediaAccess.None) return ScanResult(access, emptyMap(), 0, emptySet())
    val failed = LinkedHashMap<String, String>()
    var missing = emptySet<String>()
    attempt(WHOLE, failed) {
      store.refreshDays()
      val volumes = source.volumes()
      missing = store.setMounted(volumes)
      for (volume in volumes.sortedBy { it != PRIMARY }) attempt(volume, failed) { scan(volume, access) }
      skipped.keys.retainAll(volumes)
    }
    ScanResult(access, failed, skipped.values.sum(), missing)
  }

  /** Reads these rows again, whatever the generation says. */
  suspend fun look(volume: String, ids: List<Long>) = scanning.withLock {
    val version = source.head(volume).version
    put(volume, version, source.rows(volume, RowQuery.Ids(ids)))
  }

  private suspend inline fun attempt(volume: String, failed: MutableMap<String, String>, block: () -> Unit) {
    try {
      block()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      currentCoroutineContext().ensureActive()
      failed[volume] = e.message ?: e.javaClass.simpleName
    }
  }

  private suspend fun scan(volume: String, access: DeviceAccess) {
    val head = source.head(volume)
    val done = store.checkpoint(volume)?.takeIf { it.version == head.version && it.generation in 0..head.generation }
    val partial = access.media == MediaAccess.Partial
    // That the bytes of a file are there again moves no generation. Whether any are missing is only known once this process has
    // looked.
    if (done == head && !partial && skipped[volume] == 0) return

    var seen = 0
    suspend fun read(next: (Long) -> RowQuery, from: Long, pass: Checkpoint?) {
      var id = from
      while (true) {
        val rows = source.rows(volume, next(id))
        if (rows.isEmpty()) return
        id = rows.last().id
        put(volume, head.version, rows, pass?.let { Pass(it, id) })
        seen += rows.size
        onProgress(volume, seen)
      }
    }
    if (done == null) {
      val resumed = store.pass(volume)?.takeIf { it.start.version == head.version && it.start.generation <= head.generation }
      read({ RowQuery.Before(it, page) }, resumed?.before ?: Long.MAX_VALUE, resumed?.start ?: head)
      // What changed behind the part that was read before the interruption.
      resumed?.let { pass -> read({ RowQuery.ChangedSince(pass.start.generation, it, page) }, Long.MAX_VALUE, null) }
    } else {
      read({ RowQuery.ChangedSince(done.generation, it, page) }, Long.MAX_VALUE, null)
    }

    val visible = source.ids(volume)
    val known = store.available(volume, head.version)
    val unseen = visible.filter { known.binarySearch(it) < 0 }
    for (ids in unseen.asReversed().chunked(LOOK)) {
      put(volume, head.version, source.rows(volume, RowQuery.Ids(ids)))
    }
    if (source.access() != access || volume !in source.volumes() || source.head(volume).version != head.version) {
      throw MediaReadException("$volume changed while it was read")
    }
    // Newly picked photos keep their old generation: under partial access there is none to go on from.
    store.finish(volume, if (partial) head.copy(generation = NONE) else head, visible, access.media)
    skipped[volume] = if (unseen.isEmpty()) 0 else store.available(volume, head.version).let { now -> unseen.count { now.binarySearch(it) < 0 } }
  }

  private suspend fun put(volume: String, version: String, rows: List<MediaRow>, pass: Pass? = null) {
    // Rows of a store that was rebuilt since: their ids are those of other files here.
    if (source.head(volume).version != version) throw MediaReadException("$volume changed while it was read")
    val files = rows.mapNotNull { it.settle() }
    if (files.isNotEmpty() || pass != null) store.put(volume, version, files, pass)
  }

  private companion object {
    const val PRIMARY = "external_primary"
    const val NONE = -1L
    const val LOOK = 500
  }
}
