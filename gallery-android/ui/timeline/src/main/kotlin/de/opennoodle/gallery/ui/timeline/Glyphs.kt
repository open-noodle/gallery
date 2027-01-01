package de.opennoodle.gallery.ui.timeline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import androidx.core.graphics.createBitmap
import de.opennoodle.gallery.ui.design.components.AiStarMark

/** The marks of tiles as small bitmaps with their own soft shadow: one draw each, and no blur while drawing. */
internal class Glyphs private constructor(val size: Float, dp: Float) {
  val inset = 3 * dp

  private fun make(body: (Canvas, Paint) -> Unit): Bitmap {
    val side = (size + inset * 2).toInt()
    val bitmap = createBitmap(side, side)
    val canvas = Canvas(bitmap)
    canvas.translate(inset, inset)
    canvas.scale(size / 24f, size / 24f)
    body(canvas, Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.WHITE
      setShadowLayer(3.2f, 0f, .8f, SHADOW)
    })
    return bitmap
  }

  private fun path(data: String, color: Int = Color.WHITE) = make { c, p ->
    p.color = color
    c.drawPath(PathParser().parsePathString(data).toPath().asAndroidPath(), p)
  }

  val heart = path(
    "M12 20.8l-1.3-1.2C5.6 15 2.6 12.2 2.6 8.7 2.6 5.9 4.8 3.7 7.6 3.7c1.7 0 3.4.8 4.4 2.1 1-1.3 2.7-2.1 4.4-2.1 2.8 0 5 2.2 5 5 0 3.5-3 6.3-8.1 10.9L12 20.8z",
  )
  /** Orange, so that it is no other mark of the user's own: a model set it. */
  val aiStar = path(AiStarMark.PATH, AiStarMark.COLOR)
  val notBackedUp = path(
    "M19.35 10.04C18.67 6.59 15.64 4 12 4c-1.48 0-2.85.43-4.01 1.17l1.46 1.46C10.21 6.23 11.08 6 12 6c3.04 0 5.5 2.46 5.5 5.5v.5H19c1.66 0 3 1.34 3 3 0 1.13-.64 2.11-1.56 2.62l1.45 1.45" +
      "C23.16 18.16 24 16.68 24 15c0-2.64-2.05-4.78-4.65-4.96zM3 5.27l2.75 2.74C2.56 8.15 0 10.77 0 14c0 3.31 2.69 6 6 6h11.73l2 2L21 20.73 4.27 4 3 5.27zM7.73 10l8 8H6c-2.21 0-4-1.79-4-4s1.79-4 4-4h1.73z",
  )
  val play = path("M7.5 5.2c0-.9 1-1.5 1.8-1l10 6.6c.7.5.7 1.5 0 2l-10 6.6c-.8.5-1.8-.1-1.8-1V5.2z")
  val stack = path(
    "M3 6.5H1.2V20c0 1.5 1.2 2.8 2.8 2.8h13.500V21H4c-.6 0-1-.4-1-1V6.500zM20 1H8C6.300 1 5 2.300 5 4v12c0 1.700 1.300 3 3 3h12c1.700 0 3-1.300 3-3V4c0-1.700-1.300-3-3-3zm1 15c0 .6-.4 1-1 1H8c-.6 0-1-.4-1-1V4c0-.6.4-1 1-1h12c.6 0 1 .4 1 1v12z",
  )
  val failed = path("M12 2C6.480 2 2 6.480 2 12s4.480 10 10 10 10-4.480 10-10S17.520 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z")
  val done = path("M9.2 18.600L3.400 12.800l1.800-1.800 4 4L18.800 5.400l1.800 1.800z")
  val waiting = make { c, p ->
    p.style = Paint.Style.STROKE
    p.strokeWidth = 2.2f
    p.strokeCap = Paint.Cap.ROUND
    c.drawCircle(12f, 12f, 8.6f, p)
    c.drawLine(12f, 7f, 12f, 12f, p)
    c.drawLine(12f, 12f, 15.4f, 14f, p)
  }
  val motion = make { c, p ->
    c.drawCircle(12f, 12f, 3.2f, p)
    p.style = Paint.Style.STROKE
    p.strokeWidth = 1.9f
    c.drawCircle(12f, 12f, 6.6f, p)
    p.pathEffect = DashPathEffect(floatArrayOf(.1f, 3.9f), 0f)
    p.strokeCap = Paint.Cap.ROUND
    c.drawCircle(12f, 12f, 10.2f, p)
  }
  val animated = make { c, p ->
    p.style = Paint.Style.STROKE
    p.strokeWidth = 1.7f
    c.drawRoundRect(1.2f, 5.4f, 22.8f, 18.6f, 3f, 3f, p)
    p.style = Paint.Style.FILL
    p.textSize = 9.4f
    p.isFakeBoldText = true
    p.textAlign = Paint.Align.CENTER
    c.drawText("GIF", 12f, 15.4f, p)
  }

  companion object {
    private const val SHADOW = 0x99000000.toInt()
    private var last: Glyphs? = null
    private var lastSize = 0f

    /** One set for every grid, made when the first tile has a mark. Main thread. */
    fun of(size: Float, dp: Float): Glyphs = last?.takeIf { lastSize == size } ?: Glyphs(size, dp).also {
      last = it
      lastSize = size
    }
  }
}
