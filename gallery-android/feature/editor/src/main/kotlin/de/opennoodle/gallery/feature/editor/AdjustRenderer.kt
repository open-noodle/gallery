package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.DepthMap
import de.opennoodle.gallery.core.rest.editor.Loupe
import de.opennoodle.gallery.core.rest.editor.Portrait
import de.opennoodle.gallery.core.rest.editor.PortraitWork
import de.opennoodle.gallery.core.rest.editor.Straighten
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Where the pictures of the editor are worked out: off the main thread, except in a test, which then knows when they are there. */
internal val LocalDrawing = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.Default }

/**
 * What the canvas draws: [image], straightened by [straightened] degrees already; the canvas turns it by the rest. [loupes] are the
 * magnifiers that are in it; the canvas draws others itself.
 */
class Rendered(val image: ImageBitmap, val straightened: Double = 0.0, val loupes: List<Loupe> = emptyList())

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

  /**
   * [region] is the crop, where a vignette sits. Without one the straightening is left to the canvas, which keeps up with a finger.
   * A portrait is drawn with [depth], and what [loupes] magnify, on the straightened photo as on the server. One call at a time; one
   * that is cancelled leaves what is shown as it was.
   */
  suspend fun render(adjust: Adjust, region: CropBox = CropBox.Whole, depth: DepthMap? = null, loupes: List<Loupe> = emptyList()): Rendered {
    val portrait = adjust.portrait.takeIf { it.isActive && depth != null }
    if (adjust.hasNeutralColours && portrait == null && loupes.isEmpty()) return original
    return withContext(on) {
      val started = System.nanoTime()
      val degrees = if (adjust.vignette == 0.0 && portrait == null && loupes.isEmpty()) 0.0 else adjust.straighten
      val from = if (portrait == null) straightened(degrees) else portrayed(portrait, degrees, depth!!)
      val drawn = if (adjust.hasNeutralColours && loupes.isEmpty()) from else out
      if (adjust.hasNeutralColours) {
        if (drawn === out) from.copyInto(out)
      } else {
        val drawer = AdjustPixels(adjust, width, height, region)
        inParts(pixels.size) { drawer.apply(from, out, it.first, it.last + 1) }
      }
      Loupe.magnify(drawn, width, height, loupes, degrees)
      val target = next
      next = 1 - next
      synchronized(buffers) {
        if (released) return@withContext original
        buffers[target].setPixels(drawn, 0, width, 0, 0, width, height)
      }
      lastMillis = (System.nanoTime() - started) / 1e6
      Rendered(images[target], degrees, loupes)
    }
  }

  /** How near things are, with the photo's own edges: what the blur goes by. */
  suspend fun depthPicture(depth: DepthMap, degrees: Double): Rendered = withContext(on) {
    val work = work(degrees, depth)
    val greys = IntArray(work.near.size) { i -> (work.near[i] * 255 + 0.5f).toInt().let { AndroidColor.rgb(it, it, it) } }
    Rendered(createBitmap(work.width, work.height).also { it.setPixels(greys, 0, work.width, 0, 0, work.width, work.height) }.asImageBitmap(), degrees)
  }

  /** Nothing has to be drawn again but the colours. */
  fun holds(portrait: Portrait, degrees: Double, depth: DepthMap): Boolean = lit?.portrait == portrait && turned?.fits(degrees, depth) == true

  private suspend fun inParts(count: Int, draw: (IntRange) -> Unit) = coroutineScope {
    val step = (count + parts - 1) / parts
    (0 until parts).map { part -> async { draw(part * step until minOf(count, (part + 1) * step)) } }.awaitAll()
  }

  // What a change does not touch is kept: a colour draws no light again, a light no blur.
  private class Turned(val degrees: Double, val depth: DepthMap, val work: PortraitWork) {
    fun fits(degrees: Double, depth: DepthMap) = this.degrees == degrees && this.depth === depth
  }
  private class Blurred(val blur: Double, val focus: Double, val blurs: PortraitWork.Blurs)
  private class Lit(val portrait: Portrait, val pixels: IntArray)

  private var turned: Turned? = null
  private var blurred: Blurred? = null
  private var lit: Lit? = null
  private var litPixels: IntArray? = null

  private fun work(degrees: Double, depth: DepthMap): PortraitWork {
    turned?.takeIf { it.fits(degrees, depth) }?.let { return it.work }
    val made = PortraitWork(straightened(degrees), width, height, depth, degrees)
    turned = Turned(degrees, depth, made)
    blurred = null
    lit = null
    return made
  }

  /** The photo with the portrait, in its own colours; to be read, not drawn on. */
  private suspend fun portrayed(portrait: Portrait, degrees: Double, depth: DepthMap): IntArray {
    val work = work(degrees, depth)
    lit?.takeIf { it.portrait == portrait }?.let { return it.pixels }
    if (portrait.blur > 0 && blurred?.let { it.blur == portrait.blur && it.focus == portrait.focus } != true) {
      blurred = Blurred(portrait.blur, portrait.focus, work.blurs(portrait.blur, portrait.focus))
    }
    val blurs = blurred?.blurs.takeIf { portrait.blur > 0 }
    val into = litPixels ?: IntArray(pixels.size).also { litPixels = it }
    // Half drawn until it is done.
    lit = null
    val from = straightened(degrees)
    inParts(height) { work.paint(portrait, blurs, from, into, it) }
    lit = Lit(portrait, into)
    return into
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
