package de.opennoodle.gallery.ui.design.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
  @Test
  fun `the presets are the Flutter app's`() {
    assertEquals(
      listOf("Indigo", "DeepPurple", "Pink", "Red", "Orange", "Yellow", "Lime", "Green", "Cyan", "SlateGray"),
      ColorPreset.entries.map { it.name },
    )
    assertEquals(Color(0xFF4150AF), ColorPreset.Indigo.scheme(dark = false).primary)
    assertEquals(Color(0xFFACCBFA), ColorPreset.Indigo.scheme(dark = true).primary)
  }

  private fun contrast(a: Color, b: Color): Float {
    val (high, low) = listOf(a.luminance(), b.luminance()).sortedDescending()
    return (high + .05f) / (low + .05f)
  }

  @Test
  fun `text is readable on its surface in every preset`() {
    for (preset in ColorPreset.entries) {
      for (dark in listOf(false, true)) {
        val s: ColorScheme = preset.scheme(dark)
        for ((on, under) in listOf(
          s.onSurface to s.surface, s.onSurfaceVariant to s.surface, s.onSurface to s.surfaceContainerHighest,
          s.onPrimaryContainer to s.primaryContainer, s.onErrorContainer to s.errorContainer,
          s.inverseOnSurface to s.inverseSurface,
        )) assertTrue("$preset dark=$dark ${contrast(on, under)}", contrast(on, under) >= 4.5f)
        assertEquals("$preset", dark, s.surface.luminance() < .5f)
      }
    }
  }

  @Test
  fun `the chosen mode wins over the system's`() {
    for ((mode, system, dark) in listOf(
      Triple(ThemeMode.System, true, true), Triple(ThemeMode.System, false, false),
      Triple(ThemeMode.Light, true, false), Triple(ThemeMode.Dark, false, true),
    )) assertEquals("$mode $system", dark, ThemeSettings(mode).isDark(system))
  }
}
