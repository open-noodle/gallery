package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.ServerState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline, at start and in a session: an unreachable server signs nobody out, and requests fail at once after one failure. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReachabilityTest {
  private val foreground = MutableStateFlow(true)
  private var answer: suspend () -> Boolean? = { true }
  private var busy = false
  private val probes = mutableListOf<Long>()

  private fun TestScope.reachability() = Reachability(backgroundScope, foreground, { testScheduler.currentTime }, { busy }) {
    probes += testScheduler.currentTime
    answer()
  }

  @Test
  fun `a screen knows at its start whether the server answers`() = runTest {
    val server = reachability()
    assertEquals(ServerState.Unknown, server.state.value)
    runCurrent()
    assertEquals(ServerState.Reachable, server.state.value)
    assertTrue(server.mayTry())
  }

  @Test
  fun `a check after a move does not take the answer of the probe still asking where the app was`() = runTest {
    var at = "old"
    val old = CompletableDeferred<Boolean>()
    val asked = mutableListOf<String>()
    val server = Reachability(backgroundScope, foreground, { testScheduler.currentTime }, waits = ServerWaits(probe = 60_000), target = { at }) {
      asked += at
      if (at == "old") old.await() else true
    }
    runCurrent()
    assertEquals(listOf("old"), asked)
    at = "new"
    server.forget()
    val checked = async { server.check() }
    runCurrent()
    assertEquals("its own probe", listOf("old", "new"), asked)
    assertTrue(checked.await())
    assertEquals(ServerState.Reachable, server.state.value)
    // What the old one finds later says nothing of the new address.
    old.complete(false)
    runCurrent()
    assertEquals(ServerState.Reachable, server.state.value)
  }

  @Test
  fun `without a screen nothing probes`() = runTest {
    foreground.value = false
    val server = reachability()
    runCurrent()
    server.failed()
    advanceTimeBy(600_000)
    assertEquals(emptyList<Long>(), probes)
    foreground.value = true
    runCurrent()
    assertEquals(1, probes.size)
    assertEquals(ServerState.Reachable, server.state.value)
  }

  /** Every 5 s at most for two minutes (#1571), then with growing pauses. */
  @Test
  fun `after one failure requests fail at once, and probes come often for two minutes, then with pauses up to a minute`() = runTest {
    val server = reachability()
    runCurrent()
    probes.clear()
    answer = { false }
    server.failed()
    assertFalse(server.mayTry())
    advanceTimeBy(320_000)
    assertEquals((listOf(1L, 3) + (7L..122 step 5) + listOf(132L, 152, 192, 252, 312)).map { it * 1000 }, probes)
    answer = { true }
    advanceTimeBy(60_000)
    assertEquals(ServerState.Reachable, server.state.value)
    probes.clear()
    advanceTimeBy(600_000)
    assertEquals("no probe while it answers", emptyList<Long>(), probes)
  }

  /** Behind a VPN that needs a while after the phone woke up: no network change says that it is back. */
  @Test
  fun `a server that comes back is noticed within one short pause and one try`() {
    for (away in listOf(20_000L, 50_000, 79_000, 110_000)) runTest {
      val server = reachability()
      runCurrent()
      answer = { awaitCancellation() }
      server.failed()
      advanceTimeBy(away)
      assertEquals(ServerState.Unreachable, server.state.value)
      answer = { true }
      advanceTimeBy(8_001)
      assertEquals("back after $away ms", ServerState.Reachable, server.state.value)
    }
  }

  @Test
  fun `coming back to the app starts the short pauses over`() = runTest {
    answer = { false }
    reachability()
    advanceTimeBy(400_000)
    foreground.value = false
    advanceTimeBy(400_000)
    probes.clear()
    val back = testScheduler.currentTime
    foreground.value = true
    advanceTimeBy(17_001)
    assertEquals(listOf(0L, 1, 3, 7, 12, 17).map { it * 1000 }, probes.map { it - back })
  }

  @Test
  fun `a server that never answers is known to be gone within three seconds`() = runTest {
    answer = { awaitCancellation() }
    val server = reachability()
    advanceTimeBy(3_001)
    assertEquals(ServerState.Unreachable, server.state.value)
  }

  @Test
  fun `another network is tried at once, and the pauses start over`() = runTest {
    answer = { false }
    val server = reachability()
    advanceTimeBy(100_000)
    probes.clear()
    val changed = testScheduler.currentTime
    server.networkChanged()
    advanceTimeBy(2_000)
    assertEquals(listOf(changed, changed + 1_000), probes)
    answer = { true }
    server.networkChanged()
    runCurrent()
    assertEquals(ServerState.Reachable, server.state.value)
  }

  @Test
  fun `a network change is noticed while the server still seems to answer`() = runTest {
    val server = reachability()
    runCurrent()
    answer = { false }
    server.networkChanged()
    runCurrent()
    assertEquals(ServerState.Unreachable, server.state.value)
  }

  @Test
  fun `in the background a job may try again after a while, or on another network`() = runTest {
    foreground.value = false
    val server = reachability()
    server.failed()
    assertFalse(server.mayTry())
    advanceTimeBy(29_999)
    assertFalse(server.mayTry())
    advanceTimeBy(2)
    assertTrue(server.mayTry())
    server.failed()
    server.networkChanged()
    assertTrue(server.mayTry())
  }

  @Test
  fun `a request without an answer is given up within five seconds when the server is gone`() = runTest {
    val server = reachability()
    runCurrent()
    answer = { awaitCancellation() }
    var gaveUp = -1L
    val start = testScheduler.currentTime
    server.watch { gaveUp = testScheduler.currentTime - start }
    advanceTimeBy(5_000)
    assertEquals(4_500, gaveUp)
    assertEquals(ServerState.Unreachable, server.state.value)
  }

  @Test
  fun `a slow answer of a server that is there is waited for`() = runTest {
    val server = reachability()
    runCurrent()
    var gaveUp = false
    val watch = server.watch { gaveUp = true }
    advanceTimeBy(20_000)
    assertFalse(gaveUp)
    watch.cancel()
    probes.clear()
    advanceTimeBy(20_000)
    assertEquals("nothing is watched any more", emptyList<Long>(), probes)
  }

  @Test
  fun `callers at the same time share one probe`() = runTest {
    foreground.value = false
    answer = { delay(100); true }
    val server = reachability()
    assertEquals(listOf(true, true, true), List(3) { async { server.check() } }.awaitAll())
    assertEquals(1, probes.size)
    assertTrue(server.check())
    assertEquals("and a later one asks again", 2, probes.size)
  }

  @Test
  fun `a probe outlives the screen that asked`() = runTest {
    foreground.value = false
    answer = { delay(100); true }
    val server = reachability()
    val screen = async { server.check() }
    runCurrent()
    screen.cancel()
    advanceTimeBy(200)
    assertEquals(ServerState.Reachable, server.state.value)
  }

  @Test
  fun `a probe that is slow because an upload fills the line says nothing`() = runTest {
    val server = reachability()
    runCurrent()
    busy = true
    answer = { awaitCancellation() }
    assertTrue(server.check())
    assertEquals(ServerState.Reachable, server.state.value)
    answer = { false }
    assertFalse("a refusal does", server.check())
    assertEquals(ServerState.Unreachable, server.state.value)
  }

  @Test
  fun `with no server to ask nothing is known`() = runTest {
    answer = { null }
    val server = reachability()
    runCurrent()
    assertEquals(ServerState.Unknown, server.state.value)
  }
}
