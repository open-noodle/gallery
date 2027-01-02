package de.opennoodle.gallery.core.image

import org.junit.Assert.assertEquals
import org.junit.Test

class TargetSizeTest {
  @Test
  fun `never larger than it is`() {
    assertEquals(120 to 80, AndroidDecode.targetSize(120, 80, 4_000, isSquare = false))
    assertEquals(120 to 80, AndroidDecode.targetSize(120, 80, 4_000, isSquare = true))
  }

  @Test
  fun `scales to the shorter side`() {
    assertEquals(60 to 40, AndroidDecode.targetSize(120, 80, 40, isSquare = false))
    assertEquals(60 to 40, AndroidDecode.targetSize(120, 80, 40, isSquare = true))
    assertEquals(40 to 60, AndroidDecode.targetSize(80, 120, 40, isSquare = false))
  }

  @Test
  fun `by the longest side`() {
    assertEquals(120 to 80, AndroidDecode.longestTargetSize(120, 80, 4_000))
    assertEquals(4_000 to 1_000, AndroidDecode.longestTargetSize(12_000, 3_000, 4_000))
    assertEquals(80 to 120, AndroidDecode.longestTargetSize(80, 120, 4_000))
  }

  @Test
  fun `a panorama fits into a texture only when not square`() {
    assertEquals(8_192 to 41, AndroidDecode.targetSize(12_000, 60, 60, isSquare = false))
    assertEquals(12_000 to 60, AndroidDecode.targetSize(12_000, 60, 60, isSquare = true))
  }
}
