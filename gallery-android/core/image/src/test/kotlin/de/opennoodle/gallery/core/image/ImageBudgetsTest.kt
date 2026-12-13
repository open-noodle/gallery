package de.opennoodle.gallery.core.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageBudgetsTest {
  private val small = ImageBudgets.of(3_700L shl 20, false)
  private val large = ImageBudgets.of(5_600L shl 20, false)

  @Test
  fun `a phone with less memory keeps less`() {
    val least = ImageBudgets.of(8_000L shl 20, true)
    assertTrue(least.tiles < small.tiles && small.tiles < large.tiles)
    assertTrue(least.squares < small.squares && small.squares < large.squares)
  }

  @Test
  fun `one kind gives way to the other`() {
    assertEquals(1080 * 2400 * 4L, large.pages(1080, 2400, inUse = false))
    assertTrue(large.pages(1080, 2400, inUse = true) >= 3 * 1080 * 2400 * 4L)
    assertTrue(large.idleTiles < large.tiles)
  }

  @Test
  fun `everything together is a part of what a phone may take`() {
    val phone = large.pages(1080, 2400, inUse = true) + large.idleTiles + large.squares
    assertTrue("$phone", phone < 120L shl 20)
    val tablet = large.pages(1600, 2560, inUse = true) + large.idleTiles + large.squares
    assertTrue("$tablet", tablet < 160L shl 20)
  }
}
