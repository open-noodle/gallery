package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FetchesTest {
  private inner class Scene(val test: TestScope) {
    val fetches = Fetches(now = { test.currentTime })
    var open = 0
    var most = 0

    /** As many as may be, one after the other, [count] of them. */
    suspend fun all(count: Int, askers: Int = 64, block: suspend (Int) -> Unit) {
      var next = 0
      List(askers) {
        test.launch {
          while (next < count) {
            val number = next++
            runCatching {
              fetches.run {
                most = maxOf(most, ++open)
                try {
                  block(number)
                } finally {
                  open--
                }
              }
            }
          }
        }
      }.forEach { it.join() }
    }
  }

  private fun scene(block: suspend Scene.() -> Unit) = runTest { Scene(this).block() }

  @Test
  fun `it begins with few`() = scene {
    all(20, askers = 20) { delay(100); if (it < 6) assertEquals(6, open) }
    assertTrue("$most", most <= 9)
  }

  @Test
  fun `a server that takes no longer for more is asked for as many as may be`() = scene {
    all(400) { delay(160) }
    assertEquals(Fetches.MOST, most)
  }

  @Test
  fun `where requests wait for each other there are not many more`() = scene {
    val server = Semaphore(4)
    all(1_500) { delay(60); server.withPermit { delay(80) } }
    // Seven keep it busy.
    assertTrue("${fetches.limit}", fetches.limit in 6..12)
    assertTrue("also to find out: $most", most <= 16)
  }

  @Test
  fun `a server that works on one at a time is asked by few`() = scene {
    val server = Semaphore(1)
    all(600) { delay(60); server.withPermit { delay(150) } }
    assertTrue("${fetches.limit}", fetches.limit <= 10)
  }

  @Test
  fun `a slow way is not a busy server`() = scene {
    all(200) { delay(20) }
    var limits = 0
    all(1_500) { delay(500); limits = fetches.limit }
    assertEquals("after a change of network", Fetches.MOST, limits)
  }

  @Test
  fun `a server that refuses is asked by few, one that has some broken pictures is not`() = scene {
    all(400) { delay(100) }
    assertEquals(Fetches.MOST, fetches.limit)
    all(400) { delay(100); if (it % 20 == 0) throw AppException(AppError.Unreachable) }
    assertEquals(Fetches.MOST, fetches.limit)
    all(400) { delay(100); throw AppException(AppError.Unreachable) }
    assertEquals(Fetches.LEAST, fetches.limit)
    all(800) { delay(100) }
    assertEquals("and comes back", Fetches.MOST, fetches.limit)
  }

  @Test
  fun `that there is no picture says nothing`() = scene {
    all(300) { delay(100); throw AppException(AppError.Gone) }
    assertEquals(Fetches.LEAST, fetches.limit)
    all(300) { delay(100) }
    assertEquals(Fetches.MOST, fetches.limit)
  }

  @Test
  fun `few who ask are no reason to allow more`() = scene {
    all(400, askers = 3) { delay(100) }
    assertEquals(Fetches.LEAST, fetches.limit)
  }

  @Test
  fun `what is for later comes after everything else, and leaves room`() = scene {
    val gate = CompletableDeferred<Unit>()
    val order = ArrayList<String>()
    fun ask(name: String, isLater: () -> Boolean = { false }): Job = test.launch { fetches.run(isLater) { order += name; gate.await() } }
    val later = List(8) { ask("later") { true } }
    test.runCurrent()
    assertEquals("one place stays free", List(5) { "later" }, order)
    val now = ask("now")
    test.runCurrent()
    assertEquals("now", order.last())
    ask("next")
    gate.complete(Unit)
    test.runCurrent()
    assertEquals("before the others that waited", "next", order[6])
    (later + now).forEach { it.join() }
    assertEquals(10, order.size)
  }

  @Test
  fun `what was for later and is wanted now has its turn now`() = scene {
    val gate = CompletableDeferred<Unit>()
    val order = ArrayList<Int>()
    var wanted = -1
    repeat(8) { i -> test.launch { fetches.run({ i != wanted }) { order += i; gate.await() } } }
    test.runCurrent()
    wanted = 7
    fetches.changed()
    test.runCurrent()
    assertEquals(listOf(0, 1, 2, 3, 4, 7), order)
    gate.complete(Unit)
  }

  @Test
  fun `whoever leaves frees the place, also while waiting`() = scene {
    val gate = CompletableDeferred<Unit>()
    val open = List(6) { test.launch { fetches.run { gate.await() } } }
    var came = 0
    val waits = test.launch { fetches.run { came += 1 } }
    val last = test.launch { fetches.run { came += 10 } }
    test.runCurrent()
    waits.cancelAndJoin()
    assertEquals(0, came)
    open[0].cancelAndJoin()
    last.join()
    assertEquals(10, came)
    // A place given and left at the same moment.
    val one = test.launch { fetches.run { awaitForever() } }
    test.runCurrent()
    val two = test.launch { fetches.run { came += 100 } }
    test.runCurrent()
    one.cancel()
    two.cancel()
    test.runCurrent()
    gate.complete(Unit)
    test.runCurrent()
    assertEquals(10, came)
    var started = 0
    val held = List(40) { test.launch { fetches.run { started++; awaitForever() } } }
    test.runCurrent()
    assertEquals("every place is free again", fetches.limit, started)
    held.forEach { it.cancel() }
  }

  private suspend fun awaitForever(): Nothing = kotlinx.coroutines.awaitCancellation()
}
