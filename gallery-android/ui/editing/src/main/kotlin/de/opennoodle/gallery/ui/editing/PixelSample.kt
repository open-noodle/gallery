package de.opennoodle.gallery.ui.editing

import android.graphics.Bitmap
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import de.opennoodle.gallery.core.rest.editor.DepthMap
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.core.rest.editor.Portrait
import de.opennoodle.gallery.core.rest.editor.PortraitAim
import de.opennoodle.gallery.core.rest.editor.PortraitLight
import de.opennoodle.gallery.core.rest.editor.PortraitWork
import de.opennoodle.gallery.core.rest.editor.Tones
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.math.max
import kotlin.math.roundToInt

/** Where pictures are worked out: off the main thread, except in a test, which then knows when they are there. */
val LocalDrawing = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.Default }

/** At most [longest] pixels on its longer side; itself where it is no larger. */
fun Bitmap.shrunk(longest: Int): Bitmap {
  val part = longest.toDouble() / max(width, height)
  if (part >= 1) return this
  val w = (width * part).roundToInt().coerceAtLeast(1)
  val h = (height * part).roundToInt().coerceAtLeast(1)
  // Halved while that is enough, so that every pixel counts: one large step would skip most of them.
  var small = this
  while (small.width >= 2 * w && small.height >= 2 * h) small = small.scale(small.width / 2, small.height / 2)
  return if (small.width != w || small.height != h) small.scale(w, h) else small
}

/** A small copy of a photo as pixels. */
class PixelSample(source: Bitmap, longest: Int) {
  val width: Int
  val height: Int
  val pixels: IntArray

  init {
    val small = source.shrunk(longest)
    width = small.width
    height = small.height
    pixels = IntArray(width * height).also { small.getPixels(it, 0, width, 0, 0, width, height) }
  }

  fun picture(adjust: Adjust): ImageBitmap {
    val out = IntArray(pixels.size)
    AdjustPixels(adjust, width, height).apply(pixels, out)
    return imageOf(out)
  }

  /** How often it has each tone in these colours. */
  fun tones(adjust: Adjust): Tones {
    val colours = adjust.colours()
    return Tones(if (colours.isNeutral) pixels else IntArray(pixels.size).also { AdjustPixels(colours, width, height).apply(pixels, it) })
  }

  /** The photo as it is (null) and in every look. */
  fun looks(invert: Boolean = false): Map<Look?, ImageBitmap> =
    (listOf(null) + Look.entries).associateWith { picture(it?.adjust(100.0, invert) ?: Adjust(invert = invert)) }

  /** The photo in each light, on what [aim] says it is of. */
  fun lights(depth: DepthMap, aim: PortraitAim): Map<PortraitLight, ImageBitmap> {
    val work = PortraitWork(pixels, width, height, depth, 0.0)
    return PortraitLight.entries.associateWith { light ->
      val out = pixels.copyOf()
      if (light != PortraitLight.Natural) work.paint(Portrait.None.aimed(aim).lit(light), null, pixels, out)
      imageOf(out)
    }
  }

  private fun imageOf(out: IntArray) = createBitmap(width, height).also { it.setPixels(out, 0, width, 0, 0, width, height) }.asImageBitmap()
}
