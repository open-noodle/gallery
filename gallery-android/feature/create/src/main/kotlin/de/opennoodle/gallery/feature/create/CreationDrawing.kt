package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.graphics.withScale
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageDesign
import de.opennoodle.gallery.core.model.create.CollageFrame
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CollageView
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.Flipbook
import de.opennoodle.gallery.core.model.create.Gif
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Draws a creation, the same as the web's `creation-draw.ts`: small on its card, and large when it is saved. */
internal class CreationDrawing private constructor(
  private val picture: CreationPicture,
  private val sizes: List<CollageSize>,
  /** Null for a single photo and a flipbook, which have no page. */
  val design: CollageDesign?,
  /** Places in the picture's photos, in the order of the frames. */
  private val order: List<Int>,
) {
  /** Width by height. Of a flipbook, that of its first photo. */
  val ratio: Double get() = design?.ratio ?: (sizes[0].width / sizes[0].height)

  /**
   * One photo in memory at a time; of a flipbook, only the first. [load] gives the photo at a place of [CreationPicture.photos], with at least so many pixels on its
   * shorter side if it has them.
   */
  suspend fun draw(width: Int, load: suspend (photo: Int, side: Int) -> Bitmap): Bitmap {
    val page = createBitmap(width, max(1, (width / ratio).roundToInt()))
    val canvas = Canvas(page)
    if (design == null) {
      val photo = styled(0, side(0, width / sizes[0].width), load)
      canvas.drawBitmap(photo, null, RectF(0f, 0f, page.width.toFloat(), page.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
      return page
    }
    val frames = Collage.frames(design.layout, order.size, design.page)
    val scale = width / Collage.PAGE_WIDTH
    val drawing = CollageDrawing(design, frames, width.toDouble())
    drawing.begin(canvas)
    order.forEachIndexed { index, photo ->
      val fill = max(frames[index].box.width / sizes[photo].width, frames[index].box.height / sizes[photo].height)
      drawing.photo(canvas, index, styled(photo, side(photo, fill * scale), load), CollageView.Start)
    }
    drawing.end(canvas)
    if (picture.make == CreationMake.ThenAndNow) years(canvas, frames, scale.toFloat())
    return page
  }

  /** In full size, as the file of a photo. */
  suspend fun jpeg(load: suspend (photo: Int, side: Int) -> Bitmap): ByteArray {
    val page = draw(CollageDrawing.savedWidth(ratio), load)
    try {
      val file = ByteArrayOutputStream()
      check(page.compress(Bitmap.CompressFormat.JPEG, CollageDrawing.QUALITY, file))
      return file.toByteArray()
    } finally {
      page.recycle()
    }
  }

  /** The photos of a flipbook, each cut to the shape of the first. */
  suspend fun frames(load: suspend (photo: Int, side: Int) -> Bitmap): List<Bitmap> {
    val (width, height) = Flipbook.size(sizes[0])
    return order.map { photo ->
      val size = sizes[photo]
      val scale = max(width / size.width, height / size.height)
      val image = styled(photo, side(photo, scale), load)
      val left = ((width - size.width * scale) / 2).toFloat()
      val top = ((height - size.height * scale) / 2).toFloat()
      createBitmap(width, height).also { Canvas(it).drawBitmap(image, null, RectF(left, top, width - left, height - top), Paint(Paint.FILTER_BITMAP_FLAG)) }
    }
  }

  private fun side(photo: Int, scale: Double) = ceil(min(sizes[photo].width, sizes[photo].height) * scale).toInt()

  /** With the look, and no larger than it is drawn: a look then has fewer pixels to change. */
  private suspend fun styled(photo: Int, side: Int, load: suspend (Int, Int) -> Bitmap): Bitmap {
    currentCoroutineContext().ensureActive()
    val image = with(CollageDrawing) { load(photo, side).software() }
    if (picture.look == CreationLook.None) return image
    val scale = min(1.0, side.toDouble() / max(1, min(image.width, image.height)))
    val small = image.scale(max(1, (image.width * scale).roundToInt()), max(1, (image.height * scale).roundToInt()))
    val pixels = IntArray(small.width * small.height)
    small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
    picture.look.apply(pixels)
    return createBitmap(small.width, small.height).apply { setPixels(pixels, 0, width, 0, 0, width, height) }
  }

  /** The year on each photo of a then and now, on a pill at its lower left. */
  private fun years(canvas: Canvas, frames: List<CollageFrame>, scale: Float) {
    val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
      typeface = Typeface.DEFAULT_BOLD
      color = CollageDrawing.opaque(0x18191C)
      textSize = 44f
    }
    canvas.withScale(scale, scale) {
      order.forEachIndexed { index, photo ->
        val box = frames[index].box
        val year = picture.photos[photo].year.toString()
        val left = (box.x + 24).toFloat()
        val top = (box.y + box.height - 92).toFloat()
        drawRoundRect(RectF(left, top, left + ink.measureText(year) + 48, top + 68), 34f, 34f, pill)
        drawText(year, left + 24, top + 34 - (ink.ascent() + ink.descent()) / 2, ink)
      }
    }
  }

  companion object {
    /** [sizes] are the photos' shapes, of pictures at any scale. Null without one for every photo. */
    fun of(picture: CreationPicture, sizes: List<CollageSize>): CreationDrawing? {
      if (sizes.isEmpty() || sizes.size != picture.photos.size || sizes.any { it.width <= 0 || it.height <= 0 }) return null
      val page = picture.design(sizes)
      return CreationDrawing(picture, sizes, page?.first, page?.second ?: sizes.indices.toList())
    }

    /** A flipbook as a file. */
    fun gif(frames: List<Bitmap>): ByteArray = Gif.file(
      frames.map { frame ->
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        Gif.Image(frame.width, frame.height, pixels)
      },
      Flipbook.order(frames.size), Flipbook.DELAY,
    )
  }
}
