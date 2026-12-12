package de.opennoodle.gallery.feature.viewer

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.PhotoText
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Where the server's boxes of text land on the screen: through the photo's fit, its zoom and its pan (`ocr_overlay.widget.dart`). */
@RunWith(AndroidJUnit4::class)
class PhotoTextPlaceTest {
  /** A 4:3 photo on a 1000 × 2000 screen, zoomed by [scale] and moved by ([x], [y]), as the page draws it. */
  private fun shown(scale: Float = 1f, x: Float = 0f, y: Float = 0f, width: Int = 4000, height: Int = 3000, w: Float = 1000f, h: Float = 2000f): RectF {
    val fit = RectF()
    fitRect(width, height, w, h, fit)
    return placedRect(w / 2 + x, h / 2 + y, fit.width(), fit.height(), scale, RectF())
  }

  private val upright = PhotoText("Pizza", .25f, .2f, .75f, .2f, .75f, .4f, .25f, .4f)

  @Test
  fun `fitted, the corners are shares of the photo where it is drawn, between the bars above and below it`() {
    val at = shown()
    assertEquals(RectF(0f, 625f, 1000f, 1375f), at)
    assertArrayEquals(floatArrayOf(250f, 775f, 750f, 775f, 750f, 925f, 250f, 925f), quadOn(upright, at, FloatArray(8)), .01f)
  }

  @Test
  fun `zoomed and moved, they go with the photo`() {
    val at = shown(scale = 2f, x = 100f, y = -50f)
    // Its middle where the pan put it, twice as large around it.
    assertEquals(RectF(-400f, 200f, 1600f, 1700f), at)
    assertArrayEquals(floatArrayOf(100f, 500f, 1100f, 500f, 1100f, 800f, 100f, 800f), quadOn(upright, at, FloatArray(8)), .01f)
  }

  @Test
  fun `a turned box stays turned, is found by its own shape, and its angle is that of its first side`() {
    val turned = PhotoText("Exit", .4f, .4f, .6f, .6f, .55f, .65f, .35f, .45f)
    val at = shown(width = 1000, height = 1000, w = 1000f, h = 1000f)
    val q = quadOn(turned, at, FloatArray(8))
    assertArrayEquals(floatArrayOf(400f, 400f, 600f, 600f, 550f, 650f, 350f, 450f), q, .01f)
    assertEquals(45f, angleOf(q), .01f)
    assertTrue(inQuad(q, 475f, 525f))
    assertFalse("inside the box's bounds, outside the box", inQuad(q, 410f, 590f))
    assertFalse(inQuad(q, 700f, 700f))
  }

  @Test
  fun `a tap finds the box under it, the one drawn last where two overlap, and none beside them`() {
    val at = shown(width = 1000, height = 1000, w = 1000f, h = 1000f)
    val lines = listOf(
      PhotoText("big", .1f, .1f, .5f, .1f, .5f, .5f, .1f, .5f),
      PhotoText("small", .3f, .3f, .4f, .3f, .4f, .4f, .3f, .4f),
    )
    assertEquals(0, lineAt(lines, at, 150f, 150f))
    assertEquals(1, lineAt(lines, at, 350f, 350f))
    assertNull(lineAt(lines, at, 800f, 800f))
  }
}
