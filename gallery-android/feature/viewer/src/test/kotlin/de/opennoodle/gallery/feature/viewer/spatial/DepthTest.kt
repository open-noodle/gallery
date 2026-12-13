package de.opennoodle.gallery.feature.viewer.spatial

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** `mobile/test/gallery/spatial/depth_test.dart`, which mirrors the web's `depth.spec.ts`: the three viewers compute one scene. */
class DepthTest {
  @Test
  fun `the depth of a pixel is its red`() {
    // ARGB as Android's pixels are: alpha, red, green, blue.
    assertArrayEquals(byteArrayOf(10, 200.toByte()), depthOfPixels(intArrayOf(0xFF0A0000.toInt(), 0xFFC80102.toInt())))
  }

  @Test
  fun `the subject is the mean depth of the nearer group`() {
    // A near subject (230, 250) on a far background (20).
    val depth = bytes(20, 20, 20, 20, 20, 20, 230, 250)
    assertEquals(240f / 255, subjectDepth(depth), 1e-5f)
  }

  @Test
  fun `a flat map has the overall mean`() {
    assertEquals(100f / 255, subjectDepth(bytes(100, 100, 100)), 1e-5f)
  }

  @Test
  fun `near pixels grow by the radius in both directions`() {
    val depth = ByteArray(25)
    depth[12] = 255.toByte() // the middle of a 5 × 5 map
    val out = dilate(depth, 5, 5, 1)
    assertEquals(listOf(6, 7, 8, 11, 12, 13, 16, 17, 18), out.indices.filter { out[it] == 255.toByte() })
  }

  @Test
  fun `a radius of 0 leaves the map as it is`() {
    val depth = bytes(1, 2, 3)
    assertSame(depth, dilate(depth, 3, 1, 0))
  }

  @Test
  fun `the map as pixels repeats the depth in each colour, opaque`() {
    assertArrayEquals(intArrayOf(0xFF070707.toInt(), 0xFFC8C8C8.toInt()), pixelsOfDepth(bytes(7, 200)))
  }

  @Test
  fun `the spring settles on its target`() {
    val spring = SceneSpring()
    repeat(300) { spring.step(1f, 1f / 60) }
    assertEquals(1f, spring.position, 1e-3f)
  }

  private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
