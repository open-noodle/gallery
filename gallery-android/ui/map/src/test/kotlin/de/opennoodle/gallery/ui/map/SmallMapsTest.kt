package de.opennoodle.gallery.ui.map

import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.GeoPoint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Every drawer that is made is taken down again on the main thread, some time in a swipe (#1532). So there is one, for all the small maps. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SmallMapsTest {
  private class Drawer(val density: Float) : MapDrawer {
    val asked = ArrayList<SmallMap>()
    val done = ArrayList<(ImageBitmap?) -> Unit>()
    var hasEnded = false

    override fun draw(map: SmallMap, done: (ImageBitmap?) -> Unit) {
      check(!hasEnded) { "it was taken down" }
      asked += map
      this.done += done
    }

    override fun end() {
      hasEnded = true
    }
  }

  private val drawers = ArrayList<Drawer>()
  private val maps = SmallMaps { density -> Drawer(density).also { drawers += it } }
  private val picture = ImageBitmap(1, 1)

  private fun at(place: Int, density: Float = 2f) = SmallMap("https://example.org/style.json", MapPosition(GeoPoint(place.toDouble(), 0.0), 12.0), 300, 150, density)

  private fun TestScope.ask(map: SmallMap) = async { maps.picture(map) }.also { runCurrent() }

  @Test
  fun `one draws them all, one after the other`() = runTest {
    val first = ask(at(1))
    val second = ask(at(2))
    assertEquals("it can do one at a time", listOf(at(1)), drawers.single().asked)
    drawers.single().done[0](picture)
    runCurrent()
    assertSame(picture, first.await())
    assertEquals(listOf(at(1), at(2)), drawers.single().asked)
    drawers.single().done[1](picture)
    assertSame(picture, second.await())
    val third = ask(at(3))
    drawers.single().done[2](picture)
    assertSame(picture, third.await())
    assertFalse(drawers.single().hasEnded)
  }

  @Test
  fun `one nobody waits for any more is not begun`() = runTest {
    val first = ask(at(1))
    val gone = ask(at(2))
    val last = ask(at(3))
    gone.cancel()
    runCurrent()
    drawers.single().done[0](picture)
    first.await()
    runCurrent()
    assertEquals(listOf(at(1), at(3)), drawers.single().asked)
    last.cancel()
  }

  @Test
  fun `one left half way is drawn to its end before the next`() = runTest {
    val gone = ask(at(1))
    gone.cancel()
    val next = ask(at(2))
    assertEquals("begun too early the library gives an error", listOf(at(1)), drawers.single().asked)
    drawers.single().done[0](picture)
    runCurrent()
    assertEquals(listOf(at(1), at(2)), drawers.single().asked)
    drawers.single().done[1](picture)
    assertSame(picture, next.await())
  }

  @Test
  fun `one left half way that does not end, as without the server, holds up nobody for long`() = runTest {
    val gone = ask(at(1))
    gone.cancel()
    val next = ask(at(2))
    advanceTimeBy(400)
    runCurrent()
    assertEquals(2, drawers.size)
    assertTrue(drawers[0].hasEnded)
    assertEquals(listOf(at(2)), drawers[1].asked)
    drawers[0].done[0](picture)
    runCurrent()
    assertFalse("what the old one says late is not the new one's", next.isCompleted)
    drawers[1].done[0](picture)
    assertSame(picture, next.await())
  }

  @Test
  fun `after a failure another one draws`() = runTest {
    val failed = ask(at(1))
    drawers.single().done[0](null)
    assertNull(failed.await())
    assertTrue(drawers.single().hasEnded)
    val next = ask(at(1))
    drawers[1].done[0](picture)
    assertSame(picture, next.await())
  }

  @Test
  fun `also when nobody waited for the one that failed`() = runTest {
    ask(at(1)).cancel()
    runCurrent()
    drawers.single().done[0](null)
    ask(at(2)).cancel()
    assertEquals(2, drawers.size)
    assertTrue(drawers[0].hasEnded)
  }

  @Test
  fun `another density needs another one`() = runTest {
    val first = ask(at(1))
    drawers.single().done[0](picture)
    first.await()
    ask(at(1, density = 3f)).cancel()
    assertTrue(drawers[0].hasEnded)
    assertEquals(listOf(2f, 3f), drawers.map { it.density })
  }

  @Test
  fun `cleared, it keeps nothing of the places, and nobody waits for ever`() = runTest {
    val waiting = ask(at(1))
    val behind = ask(at(2))
    maps.clear()
    runCurrent()
    assertTrue(drawers[0].hasEnded)
    assertNull(waiting.await())
    drawers[1].done[0](picture)
    assertSame(picture, behind.await())
    maps.clear()
    assertTrue(drawers[1].hasEnded)
  }

  @Test
  fun `without the library there are none`() = runTest {
    assertNull(SmallMaps { null }.picture(at(1)))
  }
}
