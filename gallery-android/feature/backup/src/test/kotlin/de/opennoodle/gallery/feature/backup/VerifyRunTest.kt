package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.VerifyGroup
import de.opennoodle.gallery.core.backup.VerifyOutcome
import de.opennoodle.gallery.core.backup.VerifyProgress
import de.opennoodle.gallery.core.backup.VerifyResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checking every photo, beyond its page. */
@OptIn(ExperimentalCoroutinesApi::class)
class VerifyRunTest {
  private val result = VerifyResult(mapOf(VerifyGroup.BackedUp to 3), emptyMap(), NOW, false)
  private val sessions = MutableStateFlow<Any?>("anna")
  private var answer = CompletableDeferred<VerifyOutcome>()
  private var tell: (VerifyProgress) -> Unit = {}
  private var runs = 0

  private fun TestScope.run() = VerifyRun(backgroundScope, sessions) {
    runs++
    tell = it
    answer.await()
  }.also { runCurrent() }

  @Test
  fun `it tells how far it is and what came of it`() = runTest {
    val run = run()
    assertEquals(VerifyState.Idle, run.state.value)
    run.start()
    run.start()
    runCurrent()
    assertEquals("once", 1, runs)
    assertEquals(VerifyState.Running(VerifyProgress.Syncing), run.state.value)
    tell(VerifyProgress.Checking(500))
    assertEquals(VerifyState.Running(VerifyProgress.Checking(500)), run.state.value)
    answer.complete(VerifyOutcome.Checked(result))
    runCurrent()
    assertEquals(VerifyState.Done(result), run.state.value)
    answer = CompletableDeferred()
    run.start()
    runCurrent()
    assertEquals("again", 2, runs)
  }

  @Test
  fun `what stops it is said`() = runTest {
    val run = run()
    run.start()
    answer.complete(VerifyOutcome.NotPossible(GlobalReason.Offline))
    runCurrent()
    assertEquals(VerifyState.Refused(GlobalReason.Offline), run.state.value)
    answer = CompletableDeferred()
    run.start()
    answer.completeExceptionally(IllegalStateException())
    runCurrent()
    assertEquals(VerifyState.Refused(null), run.state.value)
  }

  @Test
  fun `it ends with the session, and nobody else sees its result`() = runTest {
    val run = run()
    run.start()
    runCurrent()
    sessions.value = null
    runCurrent()
    assertEquals(VerifyState.Idle, run.state.value)
    answer.complete(VerifyOutcome.Checked(result))
    runCurrent()
    assertEquals(VerifyState.Idle, run.state.value)
    sessions.value = "ben"
    runCurrent()
    run.start()
    runCurrent()
    assertEquals(VerifyState.Done(result), run.state.value)
    sessions.value = "anna"
    runCurrent()
    assertEquals(VerifyState.Idle, run.state.value)
  }
}
