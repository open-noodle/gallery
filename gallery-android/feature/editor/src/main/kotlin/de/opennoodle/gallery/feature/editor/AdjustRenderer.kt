package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.Straighten
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Where the pictures of the editor are worked out: off the main thread, except in a test, which then knows when they are there. */
internal val LocalDrawing = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.Default }

/** What the canvas draws: [image], straightened by [straightened] degrees already; the canvas turns it by the rest. */
class Rendered(val image: ImageBitmap, val straightened: Double = 0.0)

/**
 * The live preview of colours: [source] drawn as the server will save it ([AdjustPixels]), off the main thread, in as many parts as
 * there are cores. Its buffers are made once: two bitmaps take turns, so the one on screen is never written. Whoever calls waits a
 * frame between two renders (the editor does), so the one written was not drawn in the frame that is under way.
 */
class AdjustRenderer(
  private val source: Bitmap,
  private val parts: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
  private val on: CoroutineDispatcher = Dispatchers.Default,
) {
  private val width = source.width
  private val height = source.height
  private val pixels = IntArray(width * height).also { source.getPixels(it, 0, width, 0, 0, width, height) }
  private val out = IntArray(pixels.size)
  private val buffers = Array(2) { createBitmap(width, height) }

  // Two wrappers, one each: what is shown changes with every render, so Compose draws it.
  private val images = buffers.map { it.asImageBitmap() }
  private var next = 0
  val original = Rendered(source.asImageBitmap())

  // The photo straightened, for a vignette, which is drawn after it: made again only when the degrees change.
  private var straight = pixels
  private var straightDegrees = 0.0

  /** Milliseconds the last render took, for the benchmark. */
  var lastMillis: Double = 0.0
    private set

  /** [region] is the crop, where a vignette sits. Without one the straightening is left to the canvas, which keeps up with a finger. */
  suspend fun render(adjust: Adjust, region: CropBox = CropBox.Whole): Rendered {
    if (adjust.hasNeutralColours) return original
    return withContext(on) {
      val started = System.nanoTime()
      val drawer = AdjustPixels(adjust, width, height, region)
      val degrees = if (adjust.vignette == 0.0) 0.0 else adjust.straighten
      val from = straightened(degrees)
      val step = (pixels.size + parts - 1) / parts
      coroutineScope {
        (0 until parts).map { part ->
          async { drawer.apply(from, out, part * step, minOf(pixels.size, (part + 1) * step)) }
        }.awaitAll()
      }
      val target = next
      next = 1 - next
      synchronized(buffers) {
        if (released) return@withContext original
        buffers[target].setPixels(out, 0, width, 0, 0, width, height)
      }
      lastMillis = (System.nanoTime() - started) / 1e6
      Rendered(images[target], degrees)
    }
  }

  private fun straightened(degrees: Double): IntArray {
    if (degrees == 0.0) return pixels
    if (degrees != straightDegrees) {
      val turned = createBitmap(width, height)
      val zoom = Straighten.zoom(width.toDouble(), height.toDouble(), degrees).toFloat()
      Canvas(turned).withSave {
        translate(width / 2f, height / 2f)
        rotate(degrees.toFloat())
        scale(zoom, zoom)
        drawBitmap(source, -width / 2f, -height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
      }
      val into = if (straight === pixels) IntArray(pixels.size) else straight
      turned.getPixels(into, 0, width, 0, 0, width, height)
      turned.recycle()
      straight = into
      straightDegrees = degrees
    }
    return straight
  }

  private var released = false

  /**
   * Gives the two buffers back at once. Their pixels are outside the Java heap, so nothing else would collect them soon, and
   * until then the textures the GPU made of them stay too. The source is the caller's.
   */
  fun release() = synchronized(buffers) {
    released = true
    buffers.forEach { it.recycle() }
  }
}
