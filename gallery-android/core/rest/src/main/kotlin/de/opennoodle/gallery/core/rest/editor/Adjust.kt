package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * Gallery's colour adjustment (`asset_image_adjust`, `specs/2026-09-20-image-adjust-tool-design.md`): each amount from -100 to 100,
 * 0 unchanged. It is no action of Immich's `asset_edit`, which every installed app would fail to decode in its sync.
 */
@Serializable
data class Adjust(val exposure: Double = 0.0, val contrast: Double = 0.0, val saturation: Double = 0.0, val invert: Boolean = false) {
  init {
    require(exposure in RANGE && contrast in RANGE && saturation in RANGE)
  }

  val isNeutral: Boolean get() = exposure == 0.0 && contrast == 0.0 && saturation == 0.0 && !invert

  companion object {
    val RANGE = -100.0..100.0
    val Neutral = Adjust()
  }
}

/**
 * Draws [adjust] into ARGB pixels as the server renders the saved picture (`applyImageAdjust`), which is what the web previews
 * with CSS filters: `saturate()`, `invert()`, `brightness()`, `contrast()`, each clamped to the colour range before the next.
 * One colour filter of Android's cannot clamp in between, so the preview is drawn here, off the main thread. Alpha stays.
 * Within one step of the server's values; [pixels] may be [into].
 */
class AdjustPixels(adjust: Adjust) {
  private val saturation = 1 + adjust.saturation / 100
  private val mixes = saturation != 1.0

  // Tones of 0..LEVELS-1 over 0..1: exact at the 256 values of a channel, and fine enough after the saturation mix.
  private val tones = IntArray(LEVELS) { tone(it.toDouble() / (LEVELS - 1), adjust) }
  private val step = (LEVELS - 1) / 255

  // The saturate() matrix (https://www.w3.org/TR/filter-effects-1/#saturateEquivalent), times LEVELS-1 over 255.
  private val m = run {
    val s = saturation
    val scale = (LEVELS - 1).toDouble() / 255
    doubleArrayOf(
      0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s,
      0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s,
      0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s,
    ).map { (it * scale).toFloat() }.toFloatArray()
  }

  fun apply(pixels: IntArray, into: IntArray = pixels, from: Int = 0, until: Int = pixels.size) {
    val tones = tones
    if (!mixes) {
      val step = step
      for (i in from until until) {
        val p = pixels[i]
        into[i] = (p and ALPHA) or (tones[(p ushr 16 and 0xff) * step] shl 16) or (tones[(p ushr 8 and 0xff) * step] shl 8) or tones[(p and 0xff) * step]
      }
      return
    }
    val m = m
    val top = (LEVELS - 1).toFloat()
    for (i in from until until) {
      val p = pixels[i]
      val r = (p ushr 16 and 0xff).toFloat()
      val g = (p ushr 8 and 0xff).toFloat()
      val b = (p and 0xff).toFloat()
      val nr = (m[0] * r + m[1] * g + m[2] * b).coerceIn(0f, top)
      val ng = (m[3] * r + m[4] * g + m[5] * b).coerceIn(0f, top)
      val nb = (m[6] * r + m[7] * g + m[8] * b).coerceIn(0f, top)
      into[i] = (p and ALPHA) or (tones[(nr + 0.5f).toInt()] shl 16) or (tones[(ng + 0.5f).toInt()] shl 8) or tones[(nb + 0.5f).toInt()]
    }
  }

  companion object {
    private const val ALPHA = -0x1000000
    private const val LEVELS = 255 * 16 + 1

    /** One channel's value after invert, brightness and contrast, as the server has it (`tone`), in 0..255. */
    fun tone(value: Double, adjust: Adjust): Int {
      val brightness = 1 + adjust.exposure / 100
      val contrast = 1 + adjust.contrast / 100
      var v = if (adjust.invert) 1 - value else value
      if (brightness != 1.0) v = (v * brightness).coerceIn(0.0, 1.0)
      if (contrast != 1.0) v = ((v - 0.5) * contrast + 0.5).coerceIn(0.0, 1.0)
      return (v * 255).roundToInt()
    }
  }
}
