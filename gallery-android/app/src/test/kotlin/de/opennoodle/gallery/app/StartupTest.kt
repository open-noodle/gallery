package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.Redactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

class StartupTest {
  /** Longer than anything takes, however busy the machine is. */
  private val long = 120_000L
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun `a start that fails says why, waits to be tried again, and nobody who waits for it fails`() = runBlocking {
    val answers = ArrayDeque(listOf("corrupt", "still corrupt", null))
    val startup = Startup(CoroutineScope(Dispatchers.Default)) { answers.removeFirst()?.let { throw IllegalStateException(it) } ?: "up" }
    withTimeout(long) {
      assertEquals("corrupt", startup.failure.first { it != null }?.message)
      assertFalse(startup.result.isCompleted)
      startup.retry()
      assertEquals("still corrupt", startup.failure.first { it != null && it.message != "corrupt" }?.message)
      startup.retry()
      assertEquals("up", startup.result.await())
      assertNull(startup.failure.value)
    }
  }

  @Test
  fun `what a failed try opened is closed, and what it started has ended, before the next one`() = runBlocking {
    val events = java.util.concurrent.CopyOnWriteArrayList<String>()
    var tries = 0
    val startup = Startup(CoroutineScope(Dispatchers.Default)) { attempt ->
      val number = ++tries
      events += "open database $number"
      attempt.ifItFails { events += "close database $number" }
      attempt.ifItFails { events += "close what was opened on top of it $number" }
      // At work when it fails, and not still about to begin.
      attempt.scope.launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          awaitCancellation()
        } finally {
          withContext(NonCancellable) { delay(50) }
          events += "writer ended $number"
        }
      }
      delay(20)
      if (number == 1) throw IllegalStateException("after it was opened")
      "up"
    }
    withTimeout(long) {
      startup.failure.first { it != null }
      assertEquals(listOf("open database 1", "writer ended 1", "close what was opened on top of it 1", "close database 1"), events.toList())
      startup.retry()
      assertEquals("up", startup.result.await())
      assertEquals(listOf("open database 2"), events.drop(4))
    }
  }

  @Test
  fun `the shared log says first what stopped the start, and keeps what an earlier process wrote, without addresses`() {
    FileLog({ folder.root }, Redactor()).write(LogLevel.Warning, "http", "failed to connect to old.example.net/203.0.113.9:443, https://old.example.net/api")
    val shared = ByteArrayOutputStream()
    exportFailure(FileLog({ folder.root }, Redactor()), IllegalStateException("the database has version 2"), listOf("app 1.0"), shared)
    val lines = shared.toString(Charsets.UTF_8.name()).lines()
    assertTrue(lines[0], lines[0].startsWith("start failed: java.lang.IllegalStateException: the database has version 2"))
    assertEquals("app 1.0", lines[1])
    assertTrue(lines[2], "failed to connect to" in lines[2])
    for (secret in listOf("example.net", "203.0.113.9")) assertFalse(secret, secret in "$lines")
  }
}
