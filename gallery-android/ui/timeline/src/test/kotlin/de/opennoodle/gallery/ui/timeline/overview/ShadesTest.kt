package de.opennoodle.gallery.ui.timeline.overview

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.random.Random

/** Against Android's own conversions. */
@RunWith(AndroidJUnit4::class)
class ShadesTest {
  private fun near(expected: Int, found: Int, what: String) {
    for (shift in listOf(0, 8, 16, 24)) assertTrue("$what ${Integer.toHexString(expected)} ${Integer.toHexString(found)}", abs((expected ushr shift and 255) - (found ushr shift and 255)) <= 1)
  }

  private fun changed(color: Int, change: (FloatArray) -> Unit): Int {
    val hsv = FloatArray(3)
    Color.colorToHSV(color, hsv)
    change(hsv)
    return Color.HSVToColor(hsv)
  }

  @Test fun `shades are Android's`() {
    val random = Random(5)
    for (color in List(400) { 0xff000000.toInt() or random.nextInt(0x1000000) } + listOf(Color.BLACK, Color.WHITE, Color.GRAY, Color.RED)) {
      val hsv = FloatArray(3)
      Color.colorToHSV(color, hsv)
      assertEquals(hsv[1], Shades.saturation(color), .002f)
      assertEquals(hsv[2], Shades.value(color), .002f)
      near(changed(color) { it[2] = minOf(it[2], .2f) }, Shades.dark(color), "dark")
      near(changed(color) { it[1] = (it[1] * 1.2f).coerceAtMost(.7f); it[2] = it[2].coerceIn(.8f, .97f) }, Shades.vivid(color), "vivid")
      near(changed(color) { it[1] = (it[1] * 1.35f).coerceAtMost(.9f); it[2] = it[2].coerceIn(.45f, .92f) }, Shades.ribbon(color), "ribbon")
    }
  }

  @Test fun `white words can be read on every shade`() {
    val random = Random(6)
    repeat(300) { assertTrue(Shades.value(Shades.dark(0xff000000.toInt() or random.nextInt(0x1000000))) <= .21f) }
  }
}
