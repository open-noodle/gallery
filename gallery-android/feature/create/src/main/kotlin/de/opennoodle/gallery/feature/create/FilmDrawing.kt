package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.graphics.withScale
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.feature.create.CollageDrawing.Companion.software
import java.io.ByteArrayOutputStream
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Draws a film, the same as the web's `film-draw.ts`: the preview, and the title the server lays over the film. */
internal object FilmDrawing {
  /** The preview is this much smaller than the film. */
  const val PREVIEW = .5

  /** A blur is drawn this much smaller, and then enlarged. */
  private const val SMALLER = 8
  private const val DARKER = 64

  /** One photo in the frame of the film. It fills it, or is shown whole over a blurred copy of itself. */
  fun frame(picture: Bitmap, shape: Film.Shape): Bitmap {
    val photo = picture.software()
    val frame = createBitmap((shape.size.width * PREVIEW).roundToInt(), (shape.size.height * PREVIEW).roundToInt())
    val canvas = Canvas(frame)
    if (Film.fills(shape.size, CollageSize(photo.width.toDouble(), photo.height.toDouble()))) {
      canvas.drawBitmap(photo, null, photo.placedIn(frame, ::max), smooth())
    } else {
      val small = createBitmap(frame.width / SMALLER, frame.height / SMALLER)
      // Halved until it is near its size: enlarging shows what a single large step leaves out.
      var near = photo
      while (min(near.width, near.height) > 2 * max(small.width, small.height)) near = near.scale(near.width / 2, near.height / 2)
      Canvas(small).drawBitmap(near, null, near.placedIn(small, ::max), smooth())
      // As soft as the server makes it.
      blur(small, 6 * PREVIEW)
      canvas.drawBitmap(small, null, RectF(0f, 0f, frame.width.toFloat(), frame.height.toFloat()), smooth())
      canvas.drawColor(Color.argb(DARKER, 0, 0, 0))
      canvas.drawBitmap(photo, null, photo.placedIn(frame, ::min), smooth())
    }
    return frame
  }

  /** In the middle: with [max] it fills the frame, with [min] it is whole. */
  private fun Bitmap.placedIn(frame: Bitmap, choose: (Float, Float) -> Float): RectF {
    val scale = choose(frame.width / width.toFloat(), frame.height / height.toFloat())
    val left = (frame.width - width * scale) / 2
    val top = (frame.height - height * scale) / 2
    return RectF(left, top, left + width * scale, top + height * scale)
  }

  private fun smooth() = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

  /** A Gaussian one. The edges go on as they are. */
  private fun blur(bitmap: Bitmap, sigma: Double) {
    val reach = (sigma * 3).roundToInt()
    val weights = DoubleArray(reach * 2 + 1) { exp(-(it - reach) * (it - reach) / (2 * sigma * sigma)) }.let { all ->
      val sum = all.sum()
      DoubleArray(all.size) { all[it] / sum }
    }
    val width = bitmap.width
    val height = bitmap.height
    val dots = IntArray(width * height)
    bitmap.getPixels(dots, 0, width, 0, 0, width, height)
    val across = blurred(dots, weights, reach) { index, step -> index / width * width + (index % width + step).coerceIn(0, width - 1) }
    val down = blurred(across, weights, reach) { index, step -> (index / width + step).coerceIn(0, height - 1) * width + index % width }
    bitmap.setPixels(down, 0, width, 0, 0, width, height)
  }

  private inline fun blurred(dots: IntArray, weights: DoubleArray, reach: Int, at: (Int, Int) -> Int) = IntArray(dots.size) { index ->
    var red = 0.0
    var green = 0.0
    var blue = 0.0
    for (step in -reach..reach) {
      val dot = dots[at(index, step)]
      val weight = weights[step + reach]
      red += Color.red(dot) * weight
      green += Color.green(dot) * weight
      blue += Color.blue(dot) * weight
    }
    Color.rgb(red.roundToInt(), green.roundToInt(), blue.roundToInt())
  }

  /** The title in the shape of the film, [scale] as large, on nothing. */
  fun title(text: String, shape: Film.Shape, scale: Double): Bitmap {
    val size = shape.size
    val width = size.width * .84
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
      typeface = Typeface.DEFAULT_BOLD
      color = Color.WHITE
      textAlign = Paint.Align.CENTER
      textSize = (min(size.width, size.height) / 8).toFloat()
    }
    fun lines() = Film.lines(text, width) { paint.measureText(it).toDouble() }
    var lines = lines()
    while (lines.size > 3 && paint.textSize * .92 > size.height / 60) {
      paint.textSize *= .92f
      lines = lines()
    }

    val page = createBitmap((size.width * scale).roundToInt(), (size.height * scale).roundToInt())
    val x = (size.width / 2).toFloat()
    val y = (size.height / 2).toFloat()
    Canvas(page).withScale(scale.toFloat(), scale.toFloat()) {
      // Whatever the photo, the letters can be read.
      val shade = RadialGradient(x, y, (max(size.width, size.height) / 1.6).toFloat(), Color.argb(115, 0, 0, 0), Color.argb(38, 0, 0, 0), Shader.TileMode.CLAMP)
      drawRect(0f, 0f, size.width.toFloat(), size.height.toFloat(), Paint().apply { shader = shade })
      lines.forEachIndexed { index, line ->
        // One word that is too long is pressed together, as a browser does.
        paint.textScaleX = 1f
        paint.textScaleX = min(1f, width.toFloat() / max(paint.measureText(line), 1f))
        val middle = y + (index - (lines.size - 1) / 2f) * paint.textSize * 1.2f
        drawText(line, x, middle - (paint.ascent() + paint.descent()) / 2, paint)
      }
    }
    return page
  }

  /** A PNG for the server, which lays it over the film. */
  fun titleFile(text: String, shape: Film.Shape): ByteArray {
    val page = title(text, shape, 1.0)
    try {
      val file = ByteArrayOutputStream()
      check(page.compress(Bitmap.CompressFormat.PNG, 100, file))
      return file.toByteArray()
    } finally {
      page.recycle()
    }
  }

  /** What lies on what. A video that plays is between them. */
  enum class Layer { Lower, Upper, Over }

  /**
   * The [film] as it looks at [time], [width] wide. A photo that is not here yet is black. [still]: videos, which move by themselves and so do
   * not zoom.
   */
  fun draw(
    canvas: Canvas, film: Film, frames: List<Bitmap?>, title: Bitmap?, time: Double, width: Float, height: Float, still: Set<Int> = emptySet(),
    layers: Collection<Layer> = Layer.entries,
  ) {
    if (Layer.Lower in layers) canvas.drawRect(0f, 0f, width, height, Paint().apply { color = Color.BLACK })
    val paint = smooth()
    film.shots(time).forEachIndexed { place, shot ->
      val frame = frames.getOrNull(shot.index)
      if (frame == null || (if (place == 0) Layer.Lower else Layer.Upper) !in layers) return@forEachIndexed
      val zoom = if (shot.index in still) 1.0 else shot.zoom
      val aside = (width * (zoom - 1) / 2).toFloat()
      val above = (height * (zoom - 1) / 2).toFloat()
      paint.alpha = byte(shot.opacity)
      canvas.drawBitmap(frame, null, RectF(-aside, -above, width + aside, height + above), paint)
    }
    if (Layer.Over !in layers) return
    if (title != null) {
      paint.alpha = byte(film.title(time))
      canvas.drawBitmap(title, null, RectF(0f, 0f, width, height), paint)
    }
    canvas.drawRect(0f, 0f, width, height, Paint().apply { color = Color.argb(byte(1 - film.light(time)), 0, 0, 0) })
  }

  private fun byte(share: Double) = (share * 255).roundToInt()
}
