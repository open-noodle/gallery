package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.backup.Organized
import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test

/** "Organize into albums", beyond its page (slice 32). */
@OptIn(ExperimentalCoroutinesApi::class)
class OrganizeRunTest {
  private val sessions = MutableStateFlow<Any?>("anna")
  private var answer = CompletableDeferred<Organized>()
  private val asked = ArrayList<Boolean>()

  private fun TestScope.run() = OrganizeRun(backgroundScope, sessions) { relink ->
    asked += relink
    answer.await().also { answer = CompletableDeferred() }
  }.also { runCurrent() }

  @Test
  fun `it says it is under way and what came of it`() = runTest {
    val run = run()
    assertEquals(Organizing.Idle, run.state.value)
    run.start()
    runCurrent()
    assertEquals(Organizing.Running, run.state.value)
    answer.complete(Organized.Done(3))
    runCurrent()
    assertEquals(Organizing.Done(3), run.state.value)
    assertEquals(listOf(false), asked)
  }

  @Test
  fun `asked again while it runs it runs once more afterwards, relinking if either asked for it`() = runTest {
    val run = run()
    run.start()
    runCurrent()
    run.start(relink = true)
    run.start()
    runCurrent()
    assertEquals(listOf(false), asked)
    answer.complete(Organized.Done(1))
    runCurrent()
    assertEquals(listOf(false, true), asked)
    assertEquals(Organizing.Running, run.state.value)
    answer.complete(Organized.Done(0))
    runCurrent()
    assertEquals(Organizing.Done(0), run.state.value)
    assertEquals(2, asked.size)
  }

  @Test
  fun `a server that cannot be reached is told apart from other failures`() = runTest {
    val run = run()
    run.start()
    answer.complete(Organized.Failed(AppError.Offline))
    runCurrent()
    assertEquals(Organizing.Failed(away = true), run.state.value)
    run.start()
    answer.complete(Organized.Failed(AppError.Forbidden))
    runCurrent()
    assertEquals(Organizing.Failed(away = false), run.state.value)
    run.start()
    answer.complete(Organized.Off)
    runCurrent()
    assertEquals(Organizing.Idle, run.state.value)
  }

  /**
   * The app runs it on a pool of threads while the page asks on the main thread. Given a run that is just ending, when it is asked
   * again, then it runs once more: the request is never lost between the run's last look and its end.
   */
  @Test
  fun `asked from another thread just as a run ends, it runs once more`() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val calls = AtomicInteger()
      val run = OrganizeRun(scope, MutableStateFlow<Any?>("anna")) { calls.incrementAndGet(); Organized.Done(0) }
      repeat(20_000) { round ->
        run.start()
        // However the two threads met, what is asked now is done after now.
        val before = calls.get()
        run.start()
        val until = System.nanoTime() + 2_000_000_000L
        while ((calls.get() == before || run.state.value == Organizing.Running) && System.nanoTime() < until) Thread.onSpinWait()
        assertTrue("round $round: asked while running and never ran again", calls.get() > before)
      }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `another session begins with nothing`() = runTest {
    val run = run()
    run.start()
    runCurrent()
    sessions.value = "ben"
    runCurrent()
    assertEquals(Organizing.Idle, run.state.value)
  }
}
