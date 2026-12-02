package de.opennoodle.gallery.ui.map

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.icu.text.CompactDecimalFormat
import android.icu.text.NumberFormat
import java.util.Locale
import kotlin.math.ceil

/** How markers look: a photo in a frame, and how many more it stands for. Any thread. */
class MarkerPictures(private val density: Float, private val locale: Locale, private val colors: Colors) {
  class Colors(val frame: Int, val badge: Int, val onBadge: Int)

  /** The whole picture's side in pixels: the frame and room for its shadow and its badge. */
  val side = ceil(SIDE * density).toInt()

  /** As large as the photo is drawn. */
  val photoSide = ceil((FRAME - 2 * EDGE) * density).toInt()

  /** [color] is where the photo will be. */
  fun draw(photo: Bitmap?, color: Int, count: Int): Bitmap {
    val out = createBitmap(side, side)
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val half = FRAME * density / 2
    val frame = RectF(side / 2f - half, side / 2f - half, side / 2f + half, side / 2f + half)
    paint.color = colors.frame
    paint.setShadowLayer(3 * density, 0f, 1.5f * density, 0x52000000)
    canvas.drawRoundRect(frame, CORNER * density, CORNER * density, paint)
    paint.clearShadowLayer()
    frame.inset(EDGE * density, EDGE * density)
    paint.color = if (color == 0) 0xFF9E9E9E.toInt() else color
    if (photo != null) {
      val scale = maxOf(frame.width() / photo.width, frame.height() / photo.height)
      paint.shader = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(Matrix().apply {
          setScale(scale, scale)
          postTranslate(frame.centerX() - photo.width * scale / 2, frame.centerY() - photo.height * scale / 2)
        })
      }
    }
    canvas.drawRoundRect(frame, (CORNER - EDGE) * density, (CORNER - EDGE) * density, paint)
    paint.shader = null
    if (count > 1) badge(canvas, paint, countText(count))
    return out
  }

  private fun badge(canvas: Canvas, paint: Paint, text: String) {
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textSize = 12 * density
    paint.textAlign = Paint.Align.CENTER
    val width = maxOf(20 * density, paint.measureText(text) + 10 * density)
    val box = RectF(side - width - density, density, side - density, density + 20 * density)
    paint.color = colors.frame
    canvas.drawRoundRect(RectF(box).apply { inset(-1.5f * density, -1.5f * density) }, 12 * density, 12 * density, paint)
    paint.color = colors.badge
    canvas.drawRoundRect(box, 10 * density, 10 * density, paint)
    paint.color = colors.onBadge
    canvas.drawText(text, box.centerX(), box.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
  }

  internal fun countText(count: Int): String =
    if (count < 1_000) NumberFormat.getIntegerInstance(locale).format(count.toLong())
    else CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT).format(count.toLong())

  private companion object {
    const val SIDE = 68f
    const val FRAME = 52f
    const val EDGE = 2.5f
    const val CORNER = 15f
  }
}
