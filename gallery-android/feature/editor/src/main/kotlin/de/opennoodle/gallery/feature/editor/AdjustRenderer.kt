package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * The live preview of colours: [source] drawn as the server will save it ([AdjustPixels]), off the main thread, in as many parts as
 * there are cores. Its buffers are made once: two bitmaps take turns, so the one on screen is never written. Whoever calls waits a
 * frame between two renders (the editor does), so the one written was not drawn in the frame that is under way.
 */
class AdjustRenderer(private val source: Bitmap, private val parts: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) {
  private val width = source.width
  private val height = source.height
  private val pixels = IntArray(width * height).also { source.getPixels(it, 0, width, 0, 0, width, height) }
  private val out = IntArray(pixels.size)
  private val buffers = Array(2) { createBitmap(width, height) }

  // Two wrappers, one each: what is shown changes with every render, so Compose draws it.
  private val images = buffers.map { it.asImageBitmap() }
  private var next = 0
  val original: ImageBitmap = source.asImageBitmap()

  /** Milliseconds the last render took, for the benchmark. */
  var lastMillis: Double = 0.0
    private set

  suspend fun render(adjust: Adjust): ImageBitmap {
    if (adjust.isNeutral) return original
    return withContext(Dispatchers.Default) {
      val started = System.nanoTime()
      val drawer = AdjustPixels(adjust)
      val step = (pixels.size + parts - 1) / parts
      coroutineScope {
        (0 until parts).map { part ->
          async { drawer.apply(pixels, out, part * step, minOf(pixels.size, (part + 1) * step)) }
        }.awaitAll()
      }
      val target = next
      next = 1 - next
      synchronized(buffers) {
        if (released) return@withContext original
        buffers[target].setPixels(out, 0, width, 0, 0, width, height)
      }
      lastMillis = (System.nanoTime() - started) / 1e6
      images[target]
    }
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
