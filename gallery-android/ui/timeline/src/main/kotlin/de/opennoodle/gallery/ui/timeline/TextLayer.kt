package de.opennoodle.gallery.ui.timeline

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderNode
import kotlin.math.ceil

/**
 * A text as a layer that is moved and faded: newer systems make objects for every text that is measured or drawn. Several may share
 * a [paint]. Drawn more than once in a frame, every place has the alpha of the last one.
 */
internal class TextLayer(private val paint: Paint, text: String = "") {
  /** Of those that were ever to be drawn. */
  private var layer: RenderNode? = null
  private var text = ""
  private var color = 0
  private var ascent = 0f
  private var descent = 0f
  private val around = ceil(paint.shadowLayerRadius + paint.shadowLayerDy + 1)
  var width = 0f
    private set

  init {
    say(text)
  }

  fun say(text: String) {
    if (text == this.text) return
    this.text = text
    width = paint.measureText(text)
    val metrics = paint.fontMetrics
    ascent = -metrics.top
    descent = metrics.bottom
    layer = null
  }

  /** Before it is drawn. What is not drawn for a frame the system throws away. */
  fun prepare(color: Int) {
    if (text.isEmpty()) return
    val layer = layer ?: RenderNode("text").also {
      it.setHasOverlappingRendering(false)
      it.setPosition(0, 0, (width + 2 * around).toInt() + 1, (ascent + descent + 2 * around).toInt() + 1)
      layer = it
    }
    if (layer.hasDisplayList() && this.color == color) return
    this.color = color
    paint.color = color
    layer.beginRecording().drawText(text, around, around + ascent, paint)
    layer.endRecording()
  }

  fun paint(c: Canvas, x: Float, baseline: Float, alpha: Float) {
    if (text.isEmpty()) return
    val layer = layer ?: return
    if (c.isHardwareAccelerated) {
      layer.alpha = alpha
      val save = c.save()
      c.translate(x - around, baseline - ascent - around)
      c.drawRenderNode(layer)
      c.restoreToCount(save)
    } else {
      paint.color = color
      paint.alpha = (255 * alpha).toInt()
      c.drawText(text, x, baseline, paint)
    }
  }
}
