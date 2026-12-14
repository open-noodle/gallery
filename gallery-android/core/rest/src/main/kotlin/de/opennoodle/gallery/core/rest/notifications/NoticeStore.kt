package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.Serializable

/** What the phone keeps of one account's notifications. Cleared at sign-out. */
@Serializable
data class NoticeState(
  /** When this session first checked in: what came before is not posted. */
  val registeredAt: Long? = null,
  /** What is up on the phone, by tag, with the rows behind it. */
  val posted: Map<String, Set<String>> = emptyMap(),
  /** Rows to be marked read. */
  val outbox: Set<String> = emptySet(),
) {
  fun postedIds(): Map<String, Set<RemoteId>> = posted.mapValues { (_, ids) -> ids.mapNotNull(RemoteId::parse).toSet() }

  fun outboxIds(): Set<RemoteId> = outbox.mapNotNull(RemoteId::parse).toSet()
}

interface NoticeStore {
  suspend fun read(): NoticeState

  suspend fun change(change: (NoticeState) -> NoticeState): NoticeState

  suspend fun clear()
}

/** In memory, for tests and for nobody signed in. */
class MemoryNoticeStore(private var state: NoticeState = NoticeState()) : NoticeStore {
  override suspend fun read() = synchronized(this) { state }

  override suspend fun change(change: (NoticeState) -> NoticeState) = synchronized(this) { change(state).also { state = it } }

  override suspend fun clear() = synchronized(this) { state = NoticeState() }
}

/** In a file of the account's own, written whole each time. */
class FileNoticeStore(private val file: java.io.File) : NoticeStore {
  override suspend fun read(): NoticeState = synchronized(lock) { load() }

  override suspend fun change(change: (NoticeState) -> NoticeState): NoticeState = synchronized(lock) {
    change(load()).also { next ->
      file.parentFile?.mkdirs()
      val temporary = java.io.File(file.path + ".new")
      temporary.writeText(json.encodeToString(NoticeState.serializer(), next))
      if (!temporary.renameTo(file)) {
        file.delete()
        temporary.renameTo(file)
      }
    }
  }

  override suspend fun clear() = synchronized(lock) {
    file.delete()
    Unit
  }

  private fun load(): NoticeState = try {
    if (file.exists()) json.decodeFromString(NoticeState.serializer(), file.readText()) else NoticeState()
  } catch (_: IllegalArgumentException) {
    // A SerializationException too.
    NoticeState()
  } catch (_: java.io.IOException) {
    NoticeState()
  }

  private companion object {
    /** One process writes them all. */
    val lock = Any()
    val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
  }
}
