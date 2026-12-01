package de.opennoodle.gallery.ui.design.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class ThemeMode { System, Light, Dark }

/** [dynamic] takes the colors of the wallpaper, where Android has them (12 and later), over [preset]. */
data class ThemeSettings(
  val mode: ThemeMode = ThemeMode.System,
  val preset: ColorPreset = ColorPreset.Indigo,
  val dynamic: Boolean = false,
) {
  fun isDark(system: Boolean): Boolean = when (mode) {
    ThemeMode.System -> system
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
  }
}

@Composable
fun GalleryTheme(settings: ThemeSettings = ThemeSettings(), content: @Composable () -> Unit) {
  val dark = settings.isDark(isSystemInDarkTheme())
  val context = LocalContext.current
  val colors = remember(settings.preset, settings.dynamic, dark, context) {
    when {
      !settings.dynamic || Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> settings.preset.scheme(dark)
      dark -> dynamicDarkColorScheme(context)
      else -> dynamicLightColorScheme(context)
    }
  }
  MaterialTheme(colorScheme = colors, typography = GalleryTypography, content = content)
}

/** The prototype's: Material's scale, with large titles bold and tight, and labels a step heavier. */
val GalleryTypography = Typography().run {
  fun TextStyle.title(tracking: Float) = copy(fontWeight = FontWeight.Bold, letterSpacing = tracking.sp)
  copy(
    displayLarge = displayLarge.title(-1.5f),
    displayMedium = displayMedium.title(-1f),
    displaySmall = displaySmall.title(-1f),
    headlineLarge = headlineLarge.title(-.5f),
    headlineMedium = headlineMedium.title(-.5f),
    headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold),
    titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold),
  )
}
