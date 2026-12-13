package de.opennoodle.gallery.ui.timeline.overview

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Colors of photos, without Android and without allocation: a library's worth of them is read off the main thread. */
internal object Shades {
  fun saturation(color: Int): Float {
    val most = most(color)
    return if (most == 0) 0f else (most - least(color)) / most.toFloat()
  }

  fun value(color: Int): Float = most(color) / 255f

  /** How good a cover a photo of this color is likely to be: colorful, and neither dark nor blown out. */
  fun appeal(color: Int): Float = saturation(color) + (1 - abs(value(color) - .6f)) * .6f

  /** Behind words on a photo: its own color, dark enough for white text. */
  fun dark(color: Int): Int = change(color, saturation(color), min(value(color), .2f))

  /** Of a bar on that. */
  fun vivid(color: Int): Int = change(color, min(saturation(color) * 1.2f, .7f), value(color).coerceIn(.8f, .97f))

  /** In the scrubber's ribbon. */
  fun ribbon(color: Int): Int = change(color, min(saturation(color) * 1.35f, .9f), value(color).coerceIn(.45f, .92f))

  fun strength(color: Int): Float = saturation(color) * .8f + value(color) * .2f

  private fun red(c: Int) = c ushr 16 and 255
  private fun green(c: Int) = c ushr 8 and 255
  private fun blue(c: Int) = c and 255
  private fun most(c: Int) = max(red(c), max(green(c), blue(c)))
  private fun least(c: Int) = min(red(c), min(green(c), blue(c)))

  /** The same hue with another saturation and value. */
  private fun change(color: Int, saturation: Float, value: Float): Int {
    val most = most(color)
    val range = (most - least(color)).toFloat()
    fun part(c: Int): Int {
      // 1 where the color has most of it, 0 where least.
      val share = if (range == 0f) 1f else (c - least(color)) / range
      return (255 * value * (1 - saturation * (1 - share)) + .5f).toInt().coerceIn(0, 255)
    }
    val s = if (range == 0f) 0f else saturation
    val gray = (255 * value + .5f).toInt()
    return if (s == 0f) (0xff shl 24) or (gray shl 16) or (gray shl 8) or gray
    else (0xff shl 24) or (part(red(color)) shl 16) or (part(green(color)) shl 8) or part(blue(color))
  }
}
