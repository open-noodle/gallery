package de.opennoodle.gallery.core.rest.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * The preview of colours against the server's `applyImageAdjust` (`image-adjust.spec.ts`), written out again here with doubles,
 * which is what the saved picture will be.
 */
class AdjustTest {
  /** The server's function for one 8-bit pixel. */
  private fun server(r: Int, g: Int, b: Int, adjust: Adjust): Triple<Int, Int, Int> {
    val s = 1 + adjust.saturation / 100
    fun clamp(v: Double) = v.coerceIn(0.0, 1.0)
    val (fr, fg, fb) = Triple(r / 255.0, g / 255.0, b / 255.0)
    val mixed = if (s == 1.0) Triple(fr, fg, fb) else Triple(
      clamp((0.213 + 0.787 * s) * fr + (0.715 - 0.715 * s) * fg + (0.072 - 0.072 * s) * fb),
      clamp((0.213 - 0.213 * s) * fr + (0.715 + 0.285 * s) * fg + (0.072 - 0.072 * s) * fb),
      clamp((0.213 - 0.213 * s) * fr + (0.715 - 0.715 * s) * fg + (0.072 + 0.928 * s) * fb),
    )
    return Triple(AdjustPixels.tone(mixed.first, adjust), AdjustPixels.tone(mixed.second, adjust), AdjustPixels.tone(mixed.third, adjust))
  }

  private fun pixel(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

  private fun drawn(p: Int, adjust: Adjust): Int = intArrayOf(p).also { AdjustPixels(adjust).apply(it) }[0]

  @Test
  fun `each step is clamped before the next, as browsers do and the server does`() {
    // Measured in headless Chromium: exposure +100 then contrast -50 turns red 199 into 191, not 255.
    val out = drawn(pixel(255, 199, 0, 0), Adjust(exposure = 100.0, contrast = -50.0))
    assertEquals(191, out ushr 16 and 0xff)
  }

  @Test
  fun `invert comes first, so a lower exposure darkens the positive`() {
    val out = drawn(pixel(255, 0, 0, 0), Adjust(exposure = -50.0, invert = true))
    assertEquals(128, out ushr 16 and 0xff)
    assertEquals(255, drawn(pixel(255, 0, 0, 0), Adjust(invert = true)) ushr 8 and 0xff)
  }

  @Test
  fun `nothing changes without an adjustment, and alpha never changes`() {
    val random = Random(34)
    val pixels = IntArray(500) { random.nextInt() }
    val copy = pixels.copyOf()
    AdjustPixels(Adjust.Neutral).apply(pixels)
    assertTrue(pixels.contentEquals(copy))
    AdjustPixels(Adjust(40.0, -30.0, 60.0, invert = true)).apply(pixels)
    for (i in pixels.indices) assertEquals(copy[i] ushr 24, pixels[i] ushr 24)
  }

  @Test
  fun `every pixel is within one step of the server's, for any amounts`() {
    val random = Random(1124)
    val cases = listOf(Adjust(saturation = 100.0), Adjust(saturation = -100.0), Adjust(-100.0, 100.0, 0.0), Adjust(35.5, -10.0, 20.0, true)) +
      List(40) { Adjust(random.nextInt(-100, 101).toDouble(), random.nextInt(-100, 101).toDouble(), random.nextInt(-100, 101).toDouble(), random.nextBoolean()) }
    for (adjust in cases) {
      val pixels = IntArray(2_000) { pixel(255, random.nextInt(256), random.nextInt(256), random.nextInt(256)) }
      val out = IntArray(pixels.size)
      AdjustPixels(adjust).apply(pixels, out)
      for (i in pixels.indices) {
        val p = pixels[i]
        val (r, g, b) = server(p ushr 16 and 0xff, p ushr 8 and 0xff, p and 0xff, adjust)
        val q = out[i]
        assertTrue("$adjust ${Integer.toHexString(p)}", abs((q ushr 16 and 0xff) - r) <= 1 && abs((q ushr 8 and 0xff) - g) <= 1 && abs((q and 0xff) - b) <= 1)
      }
    }
  }

  @Test
  fun `a part of the pixels is drawn alone, for threads of their own`() {
    val pixels = IntArray(10) { pixel(255, 100, 100, 100) }
    AdjustPixels(Adjust(exposure = 50.0)).apply(pixels, from = 2, until = 5)
    assertEquals(listOf(100, 100, 150, 150, 150, 100), pixels.take(6).map { it ushr 16 and 0xff })
  }

  @Test
  fun `amounts are those of the web's sliders`() {
    assertTrue(Adjust(100.0, -100.0, 0.0).let { !it.isNeutral })
    assertTrue(runCatching { Adjust(exposure = 100.5) }.isFailure)
    assertEquals(150, AdjustPixels.tone(100 / 255.0, Adjust(exposure = 50.0)))
  }
}
