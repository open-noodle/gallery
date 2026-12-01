package de.opennoodle.gallery.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class StartupTest {
  @Test
  fun `a start that fails says why, waits to be tried again, and nobody who waits for it fails`() = runBlocking {
    val answers = ArrayDeque(listOf("corrupt", "still corrupt", null))
    val startup = Startup(CoroutineScope(Dispatchers.Default)) { answers.removeFirst()?.let { throw IllegalStateException(it) } ?: "up" }
    withTimeout(5_000) {
      assertEquals("corrupt", startup.failure.first { it != null }?.message)
      assertFalse(startup.result.isCompleted)
      startup.retry()
      assertEquals("still corrupt", startup.failure.first { it != null && it.message != "corrupt" }?.message)
      startup.retry()
      assertEquals("up", startup.result.await())
      assertNull(startup.failure.value)
    }
  }
}
