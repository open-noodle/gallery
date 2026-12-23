package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Marking read: kept until the server has it, a 4xx batch one by one, and an id the server refuses alone is done. */
class ReadOutboxTest {
  private val ids = List(3) { RemoteId.parse(UUID(5, it.toLong()).toString())!! }
  private val store = MemoryNoticeStore()
  private val outbox = ReadOutbox(store)
  private val server = FakeNotificationServer()

  @Test
  fun `what the server took is gone from the outbox`() = runBlocking {
    outbox.add(ids)
    assertTrue(outbox.flush(server, 5))
    assertEquals(ids.toSet(), server.read)
    assertEquals(emptySet<RemoteId>(), store.read().outboxIds())
    assertEquals("one request", listOf("read 3"), server.calls)
  }

  @Test
  fun `a server that cannot be reached leaves them for the next run`() = runBlocking {
    outbox.add(ids)
    server.away = true
    assertFalse(outbox.flush(server, 5))
    assertEquals(ids.toSet(), store.read().outboxIds())
    server.away = false
    assertTrue(outbox.flush(server, 5))
    assertEquals(ids.toSet(), server.read)
  }

  @Test
  fun `a batch refused goes one by one, an id refused alone is done and one that fails otherwise stays`() = runBlocking {
    outbox.add(ids)
    server.batchFails = AppError.Validation("one of them is not yours")
    server.idFails = { id ->
      when (id) {
        ids[0] -> AppError.Gone
        ids[1] -> AppError.Unreachable
        else -> null
      }
    }
    assertFalse(outbox.flush(server, 5))
    assertEquals(setOf(ids[2]), server.read)
    assertEquals("the one the server could not take is tried again", setOf(ids[1]), store.read().outboxIds())
    server.idFails = { null }
    assertTrue(outbox.flush(server, 5))
    assertEquals(setOf(ids[1], ids[2]), server.read)
  }
}
