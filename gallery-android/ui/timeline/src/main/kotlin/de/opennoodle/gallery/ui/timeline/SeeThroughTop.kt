package de.opennoodle.gallery.ui.timeline

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.min

/**
 * Under the title, while photos are scrolled under it: they blur and darken towards the top, and what stands on it turns white, as
 * in the system's Photos app (iOS `Scrim`). Full strength down to [SOLID] dp below the system's bar, then eased out to nothing at
 * [HEIGHT] dp: no line where it stops. The blur is of the grid's own drawing (Android 12 and later); before that, the tint alone.
 * Light and dark alike.
 */
internal class SeeThroughTop(private val dp: Float) {
  /** 0 to 1: how far it has come in. */
  var shown = 0f
    private set

  private val tint = Paint()
  private val mask = Paint().apply { blendMode = BlendMode.DST_IN }
  private var madeFor = Float.NaN
  private var content: RenderNode? = null
  private var band: RenderNode? = null

  /** Moves towards [wanted] over [FADE_MS]. True while it moves. */
  fun step(seconds: Float, wanted: Boolean): Boolean {
    val to = if (wanted) 1f else 0f
    if (shown == to) return false
    val by = seconds * 1000f / FADE_MS
    shown = if (to > shown) min(to, shown + by) else maxOf(to, shown - by)
    return shown != to
  }

  fun height(topInset: Float) = topInset + HEIGHT * dp

  /** [body] draws the grid. Nothing is made while the band stays the same. */
  fun paint(c: Canvas, width: Int, viewHeight: Int, topInset: Float, body: (Canvas) -> Unit) {
    val high = height(topInset)
    prepare(high, topInset)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && c.isHardwareAccelerated) paintBlurred(c, width, viewHeight, high, body) else body(c)
    tint.alpha = (255 * shown).toInt()
    c.drawRect(0f, 0f, width.toFloat(), high, tint)
  }

  @RequiresApi(Build.VERSION_CODES.S)
  private fun paintBlurred(c: Canvas, width: Int, viewHeight: Int, high: Float, body: (Canvas) -> Unit) {
    run {
      val content = content ?: RenderNode("grid").also { content = it }
      content.setPosition(0, 0, width, viewHeight)
      body(content.beginRecording())
      content.endRecording()
      c.drawRenderNode(content)
      val band = band ?: RenderNode("see-through").also {
        it.setRenderEffect(RenderEffect.createBlurEffect(BLUR * dp, BLUR * dp, Shader.TileMode.CLAMP))
        band = it
      }
      band.setPosition(0, 0, width, high.toInt() + 1)
      band.beginRecording().drawRenderNode(content)
      band.endRecording()
      // A light blur over the photos, not a grey band: they show to the very top.
      val layer = c.saveLayer(0f, 0f, width.toFloat(), high, null)
      c.drawRenderNode(band)
      mask.alpha = (255 * BLURRED * shown).toInt()
      c.drawRect(0f, 0f, width.toFloat(), high, mask)
      c.restoreToCount(layer)
    }
  }

  private fun prepare(high: Float, topInset: Float) {
    if (high == madeFor) return
    madeFor = high
    val edge = ((topInset + SOLID * dp) / high).coerceIn(0f, 1f)
    // Black 0.36 at the top to 0.22 where full strength ends, then eased out.
    val stops = FloatArray(STEPS + 2)
    val tints = IntArray(STEPS + 2)
    val masks = IntArray(STEPS + 2)
    stops[0] = 0f
    tints[0] = Color.argb(TOP, 0f, 0f, 0f)
    masks[0] = Color.BLACK
    for (n in 0..STEPS) {
      val t = n.toFloat() / STEPS
      val eased = 1 - t * t * (3 - 2 * t)
      stops[n + 1] = edge + (1 - edge) * t
      tints[n + 1] = Color.argb(EDGE * eased, 0f, 0f, 0f)
      masks[n + 1] = Color.argb(eased, 0f, 0f, 0f)
    }
    tint.shader = LinearGradient(0f, 0f, 0f, high, tints, stops, Shader.TileMode.CLAMP)
    mask.shader = LinearGradient(0f, 0f, 0f, high, masks, stops, Shader.TileMode.CLAMP)
  }

  companion object {
    /** The band and its full-strength part, below the system's bar, in dp. */
    const val HEIGHT = 62f
    const val SOLID = 22f
    const val FADE_MS = 240f

    /** Darkness at the top and where full strength ends. */
    const val TOP = .36f
    const val EDGE = .22f

    /** How much of the blurred photos is over the sharp ones, and how far they blur, in dp. */
    private const val BLURRED = .55f
    private const val BLUR = 12f
    private const val STEPS = 8

    /** Scrolled this far, in pixels, photos are under the title. */
    const val UNDER = 1.0
  }
}
