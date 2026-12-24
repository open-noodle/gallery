package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import de.opennoodle.gallery.core.rest.editor.Straighten
import kotlin.math.max
import kotlin.math.roundToInt

/** A small copy of a photo as pixels. */
internal class PixelSample(source: Bitmap, longest: Int) {
  val width: Int
  val height: Int
  val pixels: IntArray

  init {
    val part = longest.toDouble() / max(source.width, source.height)
    val w = if (part < 1) (source.width * part).roundToInt().coerceAtLeast(1) else source.width
    val h = if (part < 1) (source.height * part).roundToInt().coerceAtLeast(1) else source.height
    // Halved while that is enough, so that every pixel counts: one large step would skip most of them.
    var small = source
    while (small.width >= 2 * w && small.height >= 2 * h) small = small.scale(small.width / 2, small.height / 2)
    if (small.width != w || small.height != h) small = small.scale(w, h)
    width = w
    height = h
    pixels = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
  }

  fun picture(adjust: Adjust): ImageBitmap {
    val out = IntArray(pixels.size)
    AdjustPixels(adjust, width, height).apply(pixels, out)
    return createBitmap(width, height).also { it.setPixels(out, 0, width, 0, 0, width, height) }.asImageBitmap()
  }
}

internal class Samples(source: Bitmap) {
  /** For the pictures of the looks, and for Auto. */
  val small = PixelSample(source, 200)
  private val level = PixelSample(source, Straighten.SAMPLE)

  /** The degrees that make the photo straight, or null when nothing in it says so. Off the main thread. */
  fun findStraight(): Double? = Straighten.find(level.pixels, level.width, level.height)
}
