package de.opennoodle.gallery.feature.incoming

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.security.SecureRandom

/**
 * What was handed over, on the disk of this app alone (no backup), so that a page and an upload come back after the process: a
 * folder per batch with its manifest and its copies, named by numbers and never by what a sender called them.
 */
class BatchStore(private val root: File, private val now: () -> Long = System::currentTimeMillis) {
  private val random = SecureRandom()
  private val watched = HashMap<String, MutableStateFlow<Batch?>>()
  private val changed = MutableStateFlow(0L)

  /** Counts every change, for whoever keeps all of them. */
  val changes: StateFlow<Long> = changed.asStateFlow()

  /** One batch as it changes in this process; null once it is gone. Read where it is collected, which is not the main thread. */
  fun watch(id: String): Flow<Batch?> = flow {
    val known = synchronized(watched) { watched[id] } ?: MutableStateFlow(read(id)).let { read -> synchronized(watched) { watched.getOrPut(id) { read } } }
    emitAll(known)
  }

  fun batches(): List<Batch> = root.listFiles().orEmpty().mapNotNull { read(it.name) }

  private fun tell(id: String, batch: Batch?) {
    synchronized(watched) { watched[id] }?.value = batch
    changed.update { it + 1 }
  }

  fun create(purpose: Purpose): Batch {
    val id = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    return Batch(id, purpose, now()).also(::save)
  }

  /** Whole or not at all: a death while writing leaves the last one. */
  fun save(batch: Batch) {
    val folder = folderOf(batch.id) ?: return
    folder.mkdirs()
    val next = folder.resolve("$MANIFEST.new")
    next.writeText(Json.encodeToString(batch))
    if (!next.renameTo(folder.resolve(MANIFEST))) throw IOException("could not keep ${batch.id}")
    tell(batch.id, batch)
  }

  fun read(id: String): Batch? {
    val file = folderOf(id)?.resolve(MANIFEST)?.takeIf { it.isFile } ?: return null
    return try {
      Json.decodeFromString<Batch>(file.readText()).takeIf { it.id == id }
    } catch (_: SerializationException) {
      null
    } catch (_: IllegalArgumentException) {
      null
    } catch (_: IOException) {
      null
    }
  }

  /** Where the copy of a batch's file is. Null for what is no batch of this store. */
  fun fileOf(id: String, index: Int): File? = if (index < 0) null else folderOf(id)?.resolve("$index")

  /** The copy of a file that is no longer needed: uploaded. */
  fun release(id: String, index: Int) {
    fileOf(id, index)?.delete()
  }

  fun delete(id: String) {
    val folder = folderOf(id) ?: return
    folder.deleteRecursively()
    tell(id, null)
  }

  /** At a start: what is older than [IncomingRules.KEPT_MILLIS], and what is no batch. */
  fun sweep() {
    for (child in root.listFiles().orEmpty()) {
      val batch = read(child.name)
      if (batch == null || now() - batch.createdAt > IncomingRules.KEPT_MILLIS || batch.createdAt > now() + IncomingRules.KEPT_MILLIS) child.deleteRecursively()
    }
  }

  private fun folderOf(id: String): File? = if (valid.matches(id)) root.resolve(id) else null

  private companion object {
    const val MANIFEST = "batch.json"
    val valid = Regex("[0-9a-f]{16}")
  }
}
