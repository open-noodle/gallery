package de.opennoodle.gallery.feature.viewer

import androidx.compose.runtime.saveable.SaverScope
import de.opennoodle.gallery.core.model.viewer.DetailsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the pages are, without a screen. The stop of this one is 276. */
class DetailsScrollTest {
  private val shape = DetailsPage(900f, 300f)
  private val open = ViewerDetails(isOpen = true)

  /** The page of [n] is [beyond] its stop, and goes. */
  private fun ViewerDetails.leave(n: Long, beyond: Int) = PageDetails(shape, shape.stop.toInt() + beyond).let {
    came(row(n), it)
    went(row(n), it)
  }

  @Test
  fun `closed, every page begins at its picture, and open, at its stop`() {
    assertEquals(0, ViewerDetails().at(row(1), shape))
    assertEquals(276, open.at(row(1), shape))
  }

  @Test
  fun `a page that went comes back where it was`() {
    open.leave(1, beyond = 150)
    open.leave(2, beyond = 0)
    assertEquals(276 + 150, open.at(row(1), shape))
    assertEquals(276, open.at(row(2), shape))
    // It was scrolled back up meanwhile.
    open.leave(1, beyond = 0)
    assertEquals(276, open.at(row(1), shape))
  }

  @Test
  fun `closed, they forget where they were`() {
    open.leave(1, beyond = 150)
    open.close()
    open.open()
    assertEquals(276, open.at(row(1), shape))
  }

  @Test
  fun `a page made anew before the old one went is the one that counts`() {
    val old = PageDetails(shape, 276 + 150)
    val new = PageDetails(shape, 276 + 80)
    open.came(row(1), old)
    open.came(row(1), new)
    open.went(row(1), old)
    open.went(row(1), new)
    assertEquals(276 + 80, open.at(row(1), shape))
  }

  @Test
  fun `saved, they have the pages that are there too`() {
    open.leave(1, beyond = 150)
    open.came(row(2), PageDetails(shape, 276 + 40))
    val saved = with(ViewerDetails.Saver) { SaverScope { true }.save(open) }!!
    val restored = ViewerDetails.Saver.restore(saved)!!
    assertTrue(restored.isOpen)
    assertEquals(276 + 150, restored.at(row(1), shape))
    assertEquals(276 + 40, restored.at(row(2), shape))
    val closed = with(ViewerDetails.Saver) { SaverScope { true }.save(ViewerDetails()) }!!
    assertFalse(ViewerDetails.Saver.restore(closed)!!.isOpen)
  }

  @Test
  fun `in another window a page is as far into its details, and a closed one stays closed`() {
    // On its side: its stop is 116.
    val wide = DetailsPage(420f, 420f)
    val page = PageDetails(shape, 276 + 150)
    page.fits(wide)
    assertEquals(wide.stop.toInt() + 150, page.scroll.value)
    assertTrue(page.isOpen)
    val closed = PageDetails(shape, 0)
    closed.fits(wide)
    assertEquals(0, closed.scroll.value)
    assertFalse(closed.isUp)
  }

  @Test
  fun `half way to its stop it is half open`() {
    assertEquals(0f, PageDetails(shape, 0).openness)
    assertEquals(.5f, PageDetails(shape, 138).openness)
    assertEquals(1f, PageDetails(shape, 276 + 150).openness)
  }
}
