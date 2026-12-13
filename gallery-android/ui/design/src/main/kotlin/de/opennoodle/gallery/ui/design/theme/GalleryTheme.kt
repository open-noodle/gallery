package de.opennoodle.gallery.ui.design.theme

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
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
  /** Surfaces take the primary color; otherwise they are grey. */
  val colorful: Boolean = true,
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
  val colors = remember(settings, dark, context) {
    val scheme = when {
      !settings.dynamic || !hasDynamicColor -> settings.preset.scheme(dark)
      dark -> dynamicDarkColorScheme(context)
      else -> dynamicLightColorScheme(context)
    }
    if (settings.colorful) scheme else scheme.greySurfaces(dark)
  }
  // Material's own motion (sheets, menus) cannot be given our tokens yet: MotionScheme is internal in this version of it.
  MaterialTheme(colorScheme = colors, shapes = GalleryShapes, typography = GalleryTypography, content = content)
}

/** Whether Android has colors from the wallpaper. */
val hasDynamicColor: Boolean @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S) get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** `decolorizeSurfaces` of the Flutter app's `theme_data.dart`. */
internal fun ColorScheme.greySurfaces(dark: Boolean): ColorScheme {
  fun c(light: Long, night: Long) = Color(0xFF000000 or (if (dark) night else light))
  return copy(
    background = c(0xF9F9F9, 0x131313),
    onBackground = c(0x1B1B1B, 0xE2E2E2),
    surface = c(0xF9F9F9, 0x131313),
    onSurface = c(0x1B1B1B, 0xE2E2E2),
    surfaceContainerLowest = c(0xFFFFFF, 0x0E0E0E),
    surfaceContainerLow = c(0xF3F3F3, 0x1B1B1B),
    surfaceContainer = c(0xEEEEEE, 0x1F1F1F),
    surfaceContainerHigh = c(0xE8E8E8, 0x242424),
    surfaceContainerHighest = c(0xE2E2E2, 0x2E2E2E),
    surfaceDim = c(0xDADADA, 0x131313),
    surfaceBright = c(0xF9F9F9, 0x353535),
    onSurfaceVariant = c(0x4C4546, 0xCFC4C5),
    inverseSurface = c(0x303030, 0xE2E2E2),
    inverseOnSurface = c(0xF1F1F1, 0x303030),
  )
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
