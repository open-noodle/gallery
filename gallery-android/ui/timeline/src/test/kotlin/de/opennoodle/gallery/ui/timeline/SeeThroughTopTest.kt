package de.opennoodle.gallery.ui.timeline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.pow

/**
 * The Library's title stands in white over the photos scrolled under it (iOS `Scrim`). Where no photo is under it, the page's light
 * ground is: the band must make white legible there too (owner, 2026-12-06: "Library" and "April 2026" were invisible except over a
 * photo, and day headings went up under the status bar behind a faint scrim).
 *
 * - Given the light ground under the whole header, when the band is in, then white has at least 3:1 (large text) against it over
 *   the whole of the header's row, from the status bar down to where its row ends, 24 dp above where the photos begin.
 * - Then the band ends 4 dp above where the photos begin, as iOS's does, and nothing below it is touched.
 */
@RunWith(AndroidJUnit4::class)
class SeeThroughTopTest {
  private val dp = 2.625f
  private val width = 400
  private val height = 1000
  private val topInset = 80f

  /** 84 dp of header, as on a phone. */
  private val photosFrom = topInset + 84 * dp

  private fun painted(): Bitmap {
    val top = SeeThroughTop(dp)
    top.step(1f, wanted = true)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    top.paint(Canvas(bitmap), width, height, topInset, photosFrom) { it.drawColor(Color.WHITE) }
    return bitmap
  }

  private fun luminance(color: Int): Double {
    fun channel(c: Int) = (c / 255.0).let { if (it <= .03928) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
    return .2126 * channel(Color.red(color)) + .7152 * channel(Color.green(color)) + .0722 * channel(Color.blue(color))
  }

  private fun contrastWithWhite(color: Int) = 1.05 / (luminance(color) + .05)

  @Test fun `white is legible over the light ground across the header's row`() {
    val bitmap = painted()
    val rowEnd = (photosFrom - 24 * dp).toInt()
    for (y in 0..rowEnd) {
      val contrast = contrastWithWhite(bitmap.getPixel(width / 2, y))
      assertTrue("at $y of $rowEnd: $contrast", contrast >= 3.0)
    }
  }

  @Test fun `the band ends just above where the photos begin`() {
    val bitmap = painted()
    assertTrue("still in, 6 dp above", bitmap.getPixel(width / 2, (photosFrom - 6 * dp).toInt()) != Color.WHITE)
    assertEquals("nothing from 4 dp above on", Color.WHITE, bitmap.getPixel(width / 2, (photosFrom - 4 * dp).toInt() + 1))
    assertEquals(Color.WHITE, bitmap.getPixel(width / 2, (photosFrom + 10 * dp).toInt()))
  }
}
