package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.model.AssetRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A video between two windows. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeptClipTest {
  private val film = photo(1, kind = AssetKind.Video).ref
  private val other = photo(2, kind = AssetKind.Video).ref
  private val clip = FakeClip()

  private fun kept(clip: Clip = this.clip, photo: AssetRef = film, original: Boolean = false) = KeptClip.Kept(clip, photo, original, muted = false, waits = false)

  private fun TestScope.keeper() = KeptClip(backgroundScope)

  @Test
  fun `it is let go of by its window when put, and given once`() = runTest {
    val keeper = keeper()
    keeper.put(kept())
    assertTrue(clip.detached)
    assertSame(clip, keeper.take(film, original = false)?.clip)
    assertNull(keeper.take(film, original = false))
    assertEquals(0, clip.released)
  }

  @Test
  fun `another photo gets nothing, and the clip is released`() = runTest {
    val keeper = keeper()
    keeper.put(kept())
    assertNull(keeper.take(other, original = false))
    assertEquals(1, clip.released)
    assertNull(keeper.take(film, original = false))
  }

  @Test
  fun `the same photo's other file gets nothing, and the clip is released`() = runTest {
    val keeper = keeper()
    keeper.put(kept())
    assertNull(keeper.take(film, original = true))
    assertEquals(1, clip.released)
  }

  @Test
  fun `nobody takes it for five seconds, and it is released`() = runTest {
    val keeper = keeper()
    keeper.put(kept())
    advanceTimeBy(4_999)
    assertEquals(0, clip.released)
    advanceTimeBy(2)
    assertEquals(1, clip.released)
    assertNull(keeper.take(film, original = false))
  }

  @Test
  fun `one that was taken is not released later`() = runTest {
    val keeper = keeper()
    keeper.put(kept())
    keeper.take(film, original = false)
    advanceTimeBy(10_000)
    assertEquals(0, clip.released)
  }

  @Test
  fun `a second one releases the first, and has five seconds of its own`() = runTest {
    val keeper = keeper()
    val second = FakeClip()
    keeper.put(kept())
    advanceTimeBy(3_000)
    keeper.put(kept(second))
    assertEquals(1, clip.released)
    advanceTimeBy(3_000)
    assertEquals(0, second.released)
    advanceTimeBy(2_001)
    assertEquals(1, second.released)
  }

  @Test
  fun `it stays for its own photo, and goes where another is shown`() = runTest {
    val keeper = keeper()
    assertFalse(keeper.isFor(film.row))
    keeper.put(kept())
    assertTrue(keeper.isFor(film.row))
    assertFalse(keeper.isFor(other.row))
    keeper.only(film)
    assertEquals(0, clip.released)
    keeper.only(other)
    assertEquals(1, clip.released)
    assertFalse(keeper.isFor(film.row))
  }

  @Test
  fun `it is released once, however often that is asked`() = runTest {
    val keeper = keeper()
    keeper.put(kept())
    keeper.release()
    keeper.release()
    advanceTimeBy(10_000)
    assertEquals(1, clip.released)
  }
}
