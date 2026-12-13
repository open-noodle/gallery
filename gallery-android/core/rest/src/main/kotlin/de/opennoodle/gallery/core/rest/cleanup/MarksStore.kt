package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException

/**
 * Pending marks kept on the phone as they are made, so leaving, a crash or the system ending the process loses nothing
 * (`library_cleanup_marks_store.dart`). One small file per user and day (rewind) or per user and queue, in [directory]: a long queue's pile
 * of marks can be large. Saves run in the order they were asked, so a late small one never overtakes a bigger one.
 */
class MarksStore(private val directory: () -> File, private val io: CoroutineDispatcher = Dispatchers.IO) {
  private val order = Mutex()

  private fun file(key: String) = File(directory(), key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")

  private suspend fun read(key: String): JsonElement? = order.withLock {
    withContext(io) {
      try {
        file(key).takeIf { it.isFile }?.readText()?.let(Json::parseToJsonElement)
      } catch (_: IOException) {
        null
      } catch (_: IllegalArgumentException) {
        null // not JSON (kotlinx.serialization's exceptions are IllegalArgumentExceptions)
      }
    }
  }

  /** Null when there are none, or they cannot be read. */
  suspend fun load(key: String): MarkBook? = read(key)?.let(MarkBook::fromJson)?.takeIf { !it.isEmpty }

  suspend fun loadSeries(key: String): SeriesBook? = read(key)?.let(SeriesBook::fromJson)?.takeIf { !it.isEmpty }

  /** An empty book removes the file. Failures are swallowed: saving is a safety net and never breaks deciding. */
  suspend fun save(key: String, book: MarkBook) = write(key, if (book.isEmpty) null else book.toJson())

  suspend fun saveSeries(key: String, book: SeriesBook) = write(key, if (book.isEmpty) null else book.toJson())

  suspend fun delete(key: String) = write(key, null)

  private suspend fun write(key: String, json: JsonObject?) {
    val text = json?.toString()
    order.withLock {
      withContext(io) {
        try {
          val file = file(key)
          if (text == null) {
            file.delete()
          } else {
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".tmp")
            temp.writeText(text)
            if (!temp.renameTo(file)) {
              file.delete()
              temp.renameTo(file)
            }
          }
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
      }
    }
  }

  companion object {
    fun rewindKey(user: RemoteId, monthDay: Int) = "rewind-$user-$monthDay"

    fun queueKey(user: RemoteId, queue: CleanupQueue) = "${queue.wire}-$user"
  }
}
