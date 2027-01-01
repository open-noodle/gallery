package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * One-tap looks (`web/src/lib/gallery/edit/looks.ts`). A look is only a set of slider values, so the server stores and draws nothing
 * new, and every look can be changed by hand afterwards.
 */
@Serializable
enum class Look(private val full: Adjust) {
  Vivid(Adjust(contrast = 12.0, vibrance = 45.0, saturation = 8.0, shadows = 12.0)),
  Warm(Adjust(warmth = 40.0, exposure = 4.0, vibrance = 12.0)),
  Cool(Adjust(warmth = -38.0, contrast = 6.0, tint = 4.0)),
  Golden(Adjust(warmth = 62.0, tint = 10.0, highlights = -25.0, shadows = 25.0, vignette = 18.0)),
  Soft(Adjust(contrast = -16.0, shadows = 28.0, highlights = -18.0, fade = 22.0, exposure = 5.0)),
  Film(Adjust(fade = 34.0, warmth = 14.0, contrast = 10.0, saturation = -14.0, highlights = -20.0)),
  Faded(Adjust(fade = 68.0, saturation = -28.0, contrast = -8.0)),
  Dramatic(Adjust(contrast = 34.0, highlights = -30.0, shadows = -10.0, saturation = -12.0, vignette = 38.0)),
  Mono(Adjust(saturation = -100.0, contrast = 10.0)),
  Noir(Adjust(saturation = -100.0, contrast = 46.0, shadows = -30.0, vignette = 55.0)),
  ;

  /** At [strength] percent. It takes the place of the other sliders; a negative stays inverted. */
  fun adjust(strength: Double, invert: Boolean = false): Adjust =
    Amount.entries.fold(Adjust(invert = invert)) { adjust, amount -> adjust.with(amount, webRound(full[amount] * strength / 100)) }
}

/** The look the colours are, until one of them is moved by hand. */
@Serializable
data class AppliedLook(val look: Look, val strength: Double = 100.0)

/**
 * The Auto button: values for the same sliders, worked out from the tones of the photo as it was taken, in ARGB [pixels]
 * (`web/src/lib/gallery/edit/auto-adjust.ts`). The rules follow the auto adjustment of RapidRAW
 * (https://github.com/CyberTimon/RapidRAW, AGPL-3.0), with two differences the web's file explains.
 */
fun autoAdjust(pixels: IntArray, invert: Boolean = false): Adjust {
  val start = Adjust(invert = invert)
  if (pixels.isEmpty()) return start
  val count = pixels.size.toDouble()
  val brightness = IntArray(256)
  var saturation = 0.0
  var chroma = 0.0
  var red = 0.0
  var blue = 0.0
  for (p in pixels) {
    fun channel(shift: Int): Double = (p ushr shift and 0xff).let { if (invert) 255 - it else it }.toDouble()
    val r = channel(16)
    val g = channel(8)
    val b = channel(0)
    if (p ushr 24 != 0) brightness[webRound(0.213 * r + 0.715 * g + 0.072 * b).toInt()]++
    val most = max(r, max(g, b))
    val spread = most - min(r, min(g, b))
    saturation += if (most == 0.0) 0.0 else spread / most
    chroma += spread / 255
    red += r
    blue += b
  }

  /** The part of the photo from one tone up to another. */
  fun share(from: Double, to: Double): Double = (ceil(from).toInt().coerceIn(0, 256) until ceil(to).toInt().coerceIn(0, 256)).sumOf { brightness[it] } / count

  /** The tone below which a part of the pixels lie. */
  fun tone(part: Double): Double {
    var seen = 0
    return brightness.indexOfFirst {
      seen += it
      seen >= count * part
    }.toDouble()
  }

  fun between(value: Double, low: Double, high: Double) = webRound(min(max(value, low), high))

  val darkest = tone(0.01)
  val middle = tone(0.5)
  val brightest = tone(0.99)
  val white = share(250.0, 256.0)
  val bright = share(240.0, 256.0)
  val wanted = 1 + (120 / max(middle, 12.0) - 1) * 0.45
  val exposure = when {
    wanted > 1 -> between((min(wanted, min(247 / max(brightest, 12.0), 1.6)) - 1) * 100, 0.0, 60.0)
    white < 0.005 -> between((wanted - 1) * 40, -8.0, 0.0)
    else -> 0.0
  }
  val lift = 1 + exposure / 100
  val range = max((brightest - darkest) * lift, 1.0)
  val dark = share(0.0, 32 / lift)
  val isColourful = chroma / count > 0.02
  return start.copy(
    exposure = exposure,
    contrast = between((220 / range - 1) * (if (bright > 0.02) 10 else 20), 0.0, 22.0),
    shadows = if (dark > 0.05) between(dark * 60, 0.0, 40.0) else 0.0,
    highlights = if (bright > 0.02) between((white - bright) * 92, -30.0, 0.0) else 0.0,
    vibrance = if (isColourful) between((0.2 - saturation / count) * 120, 0.0, 20.0) else 0.0,
    // The orange base of a film negative is a cast that nobody meant.
    warmth = if (isColourful && invert) between((blue - red) / (red + blue) * 250, -25.0, 25.0) else 0.0,
  )
}
