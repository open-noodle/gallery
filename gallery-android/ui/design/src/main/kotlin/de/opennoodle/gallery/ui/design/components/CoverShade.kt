package de.opennoodle.gallery.ui.design.components

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.max

/**
 * The shade under words over a cover: the cover's own colour, as dark as a fifth at most, so that white words read on it whatever
 * the photo (`captionShade` of the iOS app). [argb] 0 is a colour not known: a dark grey.
 */
fun coverShade(argb: Int): Color {
  val rgb = if (argb == 0) UNKNOWN else argb
  val r = (rgb shr 16 and 0xff) / 255f
  val g = (rgb shr 8 and 0xff) / 255f
  val b = (rgb and 0xff) / 255f
  val value = max(r, max(g, b))
  if (value <= MOST) return Color(r, g, b)
  // The same hue and saturation at a lower value: every channel by the same factor.
  val by = MOST / value
  return Color(r * by, g * by, b * by)
}

/** Clear at the top, the cover's shade towards the bottom, as the iOS app's `Captioned`. */
fun coverShadeBrush(argb: Int): Brush {
  val dark = coverShade(argb)
  return Brush.verticalGradient(.2f to Color.Transparent, .72f to dark.copy(alpha = .62f), 1f to dark.copy(alpha = .94f))
}

private const val MOST = .2f
private const val UNKNOWN = 0x333333
