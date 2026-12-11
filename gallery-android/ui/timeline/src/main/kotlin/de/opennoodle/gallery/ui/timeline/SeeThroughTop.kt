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
 * in the system's Photos app (iOS `Scrim`). As iOS's, it covers the whole header: full strength down to where the header's row ends,
 * [ROW_GAP] dp above where the photos begin, then eased out to nothing [END] dp above them: no line where it stops. Dark enough that
 * white has 3:1 also where no photo is under it and the page's light ground shows (owner, 2026-12-06: the title was invisible there);
 * iOS gets that darkness from its dark material, here the tint gives it alone. The blur is of the grid's own drawing (Android 12 and
 * later); before that, the tint alone. Light and dark alike.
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

  /** Where it ends: just above where the photos begin, and never less than the old band below the system's bar. */
  fun height(topInset: Float, photosFrom: Float) = maxOf(photosFrom - END * dp, topInset + MIN_HEIGHT * dp)

  /** [body] draws the grid. Nothing is made while the band stays the same. */
  fun paint(c: Canvas, width: Int, viewHeight: Int, topInset: Float, photosFrom: Float, body: (Canvas) -> Unit) {
    val high = height(topInset, photosFrom)
    prepare(high, maxOf(topInset, photosFrom - ROW_GAP * dp))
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

  private var solidFor = Float.NaN

  /** Full strength down to [solid]. */
  private fun prepare(high: Float, solid: Float) {
    if (high == madeFor && solid == solidFor) return
    madeFor = high
    solidFor = solid
    val edge = (solid / high).coerceIn(0f, 1f)
    // Black TOP at the top to EDGE where full strength ends, then eased out.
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
    /** Where full strength ends and where the band ends, in dp above where the photos begin (iOS: 44 and 4 points). */
    const val ROW_GAP = 24f
    const val END = 4f

    /** A header shorter than this still has the band this far below the system's bar, in dp. */
    const val MIN_HEIGHT = 62f
    const val FADE_MS = 240f

    /** Darkness at the top and where full strength ends: white has 3:1 on the light ground down to there. */
    const val TOP = .52f
    const val EDGE = .46f

    /** How much of the blurred photos is over the sharp ones, and how far they blur, in dp. */
    private const val BLURRED = .55f
    private const val BLUR = 12f
    private const val STEPS = 8

    /** Scrolled this far, in pixels, photos are under the title. */
    const val UNDER = 1.0
  }
}
