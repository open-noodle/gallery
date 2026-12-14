package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Rows to be marked read, kept until the server has them: a dismissal may come offline, and the process may end before it is sent.
 * A batch the server refuses (4xx) goes one by one, and an id it refuses alone is done: it is not there, or not the user's.
 */
class ReadOutbox(private val store: NoticeStore) {
  private val turn = Mutex()

  suspend fun add(ids: Collection<RemoteId>) {
    if (ids.isEmpty()) return
    store.change { it.copy(outbox = it.outbox + ids.map { id -> "$id" }) }
  }

  /** True when nothing is left. */
  suspend fun flush(server: NotificationServer, now: Long): Boolean = turn.withLock {
    val waiting = store.read().outboxIds()
    if (waiting.isEmpty()) return@withLock true
    val done = try {
      server.markRead(waiting, now)
      waiting
    } catch (e: AppException) {
      if (!e.error.isRefusal || waiting.size == 1) {
        if (e.error.isRefusal) waiting else emptySet()
      } else {
        waiting.filterTo(HashSet()) { id ->
          try {
            server.markRead(listOf(id), now)
            true
          } catch (one: AppException) {
            one.error.isRefusal
          }
        }
      }
    }
    store.change { it.copy(outbox = it.outbox - done.map { id -> "$id" }.toSet()) }.outbox.isEmpty()
  }

  private val AppError.isRefusal: Boolean
    get() = this == AppError.Forbidden || this == AppError.Gone || this == AppError.Unsupported || this is AppError.Validation || this == AppError.Quota
}
