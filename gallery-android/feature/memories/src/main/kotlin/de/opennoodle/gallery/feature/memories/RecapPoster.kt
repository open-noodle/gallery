package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withScale
import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.min

/** The picture at the end of a recap, on its page and in the file that is shared. It is 360 units wide, whatever that is in pixels. */
internal class RecapPoster(recap: Recap, words: RecapWords, private val isRightToLeft: Boolean) {
  val photos = recap.spread(PLACES.size)
  private val title = recap.year?.toString() ?: words.title()
  private val lines = listOfNotNull(words.photos(recap.count), if (recap.countryCount > 0) words.countries(recap.countryCount) else null)

  /** [corner] in units: none in a file, whose corners cannot be seen through. */
  fun draw(canvas: Canvas, width: Float, corner: Float, picture: (RecapPhoto) -> Bitmap?, color: (RecapPhoto) -> Int) {
    canvas.withScale(width / WIDTH, width / WIDTH) {
      val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.color = Color.WHITE }
      canvas.drawRoundRect(0f, 0f, WIDTH, HEIGHT, corner, corner, fill)
      val cell = (WIDTH - 2 * EDGE - 2 * GAP) / 3
      for ((k, photo) in photos.withIndex()) {
        val (column, row, span) = PLACES[k]
        val side = cell * span + GAP * (span - 1)
        val left = if (isRightToLeft) WIDTH - EDGE - column * (cell + GAP) - side else EDGE + column * (cell + GAP)
        val place = RectF(left, EDGE + row * (cell + GAP), left + side, EDGE + row * (cell + GAP) + side)
        canvas.withClip(Path().apply { addRoundRect(place, ROUND, ROUND, Path.Direction.CW) }) {
          drawColor(color(photo))
          picture(photo)?.let { drawBitmap(it, middle(it), place, fill) }
        }
      }
      write(canvas)
    }
  }

  private fun write(canvas: Canvas) {
    val start = if (isRightToLeft) WIDTH - EDGE - 4 else EDGE + 4
    val end = WIDTH - start
    val large = ink(30f, 800, if (isRightToLeft) Paint.Align.RIGHT else Paint.Align.LEFT)
    val small = ink(13f, 700, if (isRightToLeft) Paint.Align.LEFT else Paint.Align.RIGHT)
    val room = WIDTH - 2 * (EDGE + 4) - 12
    val wanted = large.measureText(title) + lines.maxOf(small::measureText)
    if (wanted > room) for (paint in listOf(large, small)) paint.textSize *= room / wanted
    canvas.drawText(title, start, BASE, large)
    for ((k, line) in lines.withIndex()) canvas.drawText(line, end, BASE - (lines.size - 1 - k) * 16, small)
  }

  private fun ink(size: Float, weight: Int, align: Paint.Align) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
    color = INK
    textSize = size
    textAlign = align
    typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), weight, false)
  }

  /** The largest square of it. */
  private fun middle(bitmap: Bitmap): Rect {
    val side = min(bitmap.width, bitmap.height)
    val left = (bitmap.width - side) / 2
    val top = (bitmap.height - side) / 2
    return Rect(left, top, left + side, top + side)
  }

  /** As a picture to hand on, [SHARED] pixels wide. Null where a photo of it cannot be had: there is nothing to hand on then. */
  suspend fun file(pictures: MemoryPictures): Bitmap? {
    if (photos.isEmpty()) return null
    val found = HashMap<RecapPhoto, Bitmap>()
    for (photo in photos) found[photo] = pictures.loadFull(photo.details, SHARED * 2 / 3) ?: return null
    return withContext(Dispatchers.Default) {
      // What lies with the GPU cannot be drawn here.
      val drawable = found.mapValues { (_, it) -> if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
      createBitmap(SHARED, (SHARED * HEIGHT / WIDTH).toInt()).also { draw(Canvas(it), SHARED.toFloat(), 0f, drawable::get, pictures::colorOf) }
    }
  }

  companion object {
    const val WIDTH = 360f
    const val HEIGHT = 430f
    const val CORNER = 16f
    private const val SHARED = 1080
    private const val EDGE = 12f
    private const val GAP = 8f
    private const val ROUND = 8f
    private const val BASE = HEIGHT - EDGE - 12
    private const val INK = 0xFF171717.toInt()

    /** A large one, and up to five around it: column, row, and how many cells wide. */
    private val PLACES = listOf(Triple(0, 0, 2), Triple(2, 0, 1), Triple(2, 1, 1), Triple(0, 2, 1), Triple(1, 2, 1), Triple(2, 2, 1))
  }
}

internal fun MemoryPictures.colorOf(photo: RecapPhoto): Int = color(photo.details)
