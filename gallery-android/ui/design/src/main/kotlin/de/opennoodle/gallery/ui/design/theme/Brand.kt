package de.opennoodle.gallery.ui.design.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.ui.design.components.MainColors

/**
 * The brand's own page, sign-in (specs/2026-12-03-android-sign-in-intro-design.md): dark in every theme, its main button
 * ivory. Like [OnPhoto], the only other place fixed colours are allowed.
 */
object Brand {
  /** The violet lift towards the top, the near-black, and the edges. */
  val lift = Color(0xFF17131D)
  val ink = Color(0xFF0B0A0D)
  val edge = Color(0xFF060508)

  val ivory = Color(0xFFF6F1E7)
  val ivoryLow = Color(0xFFE4DCCB)
  val onIvory = Color(0xFF141217)

  /** Text on [ink]. */
  val content = Color(0xFFF3EFE8)

  /** Fields: a translucent fill and a hairline. */
  val fieldFill = Color(0x0DFFFFFF)
  val fieldFocused = Color(0x17FFFFFF)
  val hairline = Color(0x1FFFFFFF)
  val fieldShape = RoundedCornerShape(18.dp)

  /** The film grain's opacity. */
  const val GRAIN = .07f

  /** The logo's five petals, in the order of [de.opennoodle.gallery.ui.design.components.Logo]. */
  val petals = listOf(Color(0xFF4E82F3), Color(0xFF6FC154), Color(0xFFECB32A), Color(0xFFD72D26), Color(0xFFB17DFF))

  /** The page's main button: ivory, with a sheen passing now and then. */
  val button = MainColors(Brush.verticalGradient(listOf(ivory, ivoryLow)), onIvory, sheen = true)

  /** The app's name as the page's title: the title style, larger. */
  val name = TextStyle(fontSize = 40.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, color = ivory)

  val colors = darkColorScheme(
    primary = ivory,
    onPrimary = onIvory,
    primaryContainer = Color(0xFF2A2630),
    onPrimaryContainer = ivory,
    secondaryContainer = Color(0xFF26232B),
    onSecondaryContainer = ivory,
    background = ink,
    onBackground = content,
    surface = ink,
    onSurface = content,
    onSurfaceVariant = Color(0xFFA9A59F),
    surfaceContainerLowest = edge,
    surfaceContainerLow = Color(0xFF110F14),
    surfaceContainer = Color(0xFF16141A),
    surfaceContainerHigh = Color(0xFF1C1A20),
    surfaceContainerHighest = Color(0xFF242228),
    outline = Color(0xFF4A4650),
    outlineVariant = Color(0xFF2E2B33),
    inverseSurface = ivory,
    inverseOnSurface = onIvory,
    inversePrimary = onIvory,
  )
}

/** The brand's page: [Brand.colors] whatever the theme, the app's shapes and type. */
@Composable
fun BrandTheme(content: @Composable () -> Unit) =
  MaterialTheme(colorScheme = Brand.colors, shapes = GalleryShapes, typography = GalleryTypography, content = content)
