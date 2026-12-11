package de.opennoodle.gallery.ui.design.components

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Test

/** The shade under words over a cover: the cover's own colour, darkened (`captionShade` of the iOS app's `Cards.swift`). */
class CoverShadeTest {
  /** Hue in degrees, saturation, value. */
  private fun hsv(argb: Int) = java.awt.Color.RGBtoHSB(argb shr 16 and 0xff, argb shr 8 and 0xff, argb and 0xff, null).let { floatArrayOf(it[0] * 360, it[1], it[2]) }

  @Test
  fun `a bright cover gives its own hue, at most a fifth bright`() {
    val red = hsv(coverShade(0xFFE04030.toInt()).toArgb())
    assertEquals(hsv(0xFFE04030.toInt())[0], red[0], 1.5f)
    assertEquals(.2f, red[2], .01f)
  }

  @Test
  fun `a dark cover stays as it is`() {
    assertEquals(0xFF101820.toInt(), coverShade(0xFF101820.toInt()).toArgb())
  }

  @Test
  fun `no colour known is a dark grey`() {
    assertEquals(.2f, hsv(coverShade(0).toArgb())[2], .01f)
    assertEquals(0f, hsv(coverShade(0).toArgb())[1], .01f)
  }
}
