package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class PixelSize(val width: Int, val height: Int)

/** Where a photo is drawn, filling it: one size for each way the screen is held. Its bitmap takes no more than [maxBytes]. */
data class WidgetBox(val sizes: List<PixelSize>, val maxBytes: Long) {
  init {
    require(sizes.isNotEmpty())
  }

  /** The shorter side a picture needs, of whatever shape it is. */
  val side: Int get() = min(MAX_SIDE, sizes.maxOf { max(it.width, it.height) })

  companion object {
    /** The server's previews are as large. */
    const val MAX_SIDE = 1440

    /**
     * Android takes no widget whose bitmaps are larger than six bytes for each pixel of the screen, one and a half screens. Half of
     * it, so that there is room while one picture follows another.
     */
    fun maxBytes(screen: PixelSize): Long = 6L * screen.width * screen.height / 2
  }
}

/** How much of a picture is kept, around its middle, and how large it becomes. */
data class PicturePlan(val keep: PixelSize, val size: PixelSize) {
  companion object {
    /** All that any of the [box]'s sizes show of it, at the size of the largest, and never larger than it is. */
    fun of(picture: PixelSize, box: WidgetBox): PicturePlan {
      fun cover(to: PixelSize) = max(to.width / picture.width.toDouble(), to.height / picture.height.toDouble())
      val keep = PixelSize(
        box.sizes.maxOf { ceil(it.width / cover(it)).toInt() }.coerceIn(1, picture.width),
        box.sizes.maxOf { ceil(it.height / cover(it)).toInt() }.coerceIn(1, picture.height),
      )
      val bytes = 4.0 * keep.width * keep.height
      val scale = min(1.0, min(box.sizes.maxOf(::cover), sqrt(box.maxBytes / bytes)))
      return PicturePlan(keep, PixelSize(scaled(keep.width, scale), scaled(keep.height, scale)))
    }

    private fun scaled(length: Int, by: Double) = max(1, if (by == 1.0) length else (length * by).toInt())
  }
}

/** As it is kept and drawn. */
internal fun Bitmap.forWidget(box: WidgetBox): ByteArray {
  val plan = PicturePlan.of(PixelSize(width, height), box)
  val left = ((width - plan.keep.width) / 2.0).roundToInt()
  val top = ((height - plan.keep.height) / 2.0).roundToInt()
  val out = createBitmap(plan.size.width, plan.size.height)
  Canvas(out).drawBitmap(
    this, Rect(left, top, left + plan.keep.width, top + plan.keep.height), Rect(0, 0, out.width, out.height),
    Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
  )
  return try {
    ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
  } finally {
    out.recycle()
  }
}

private const val QUALITY = 90
