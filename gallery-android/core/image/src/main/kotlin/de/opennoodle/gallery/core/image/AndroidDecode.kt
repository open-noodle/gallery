package de.opennoodle.gallery.core.image

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.AnimatedImageDrawable
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * What the system decodes: JPEG, PNG, GIF and WebP everywhere, HEIC where the phone has the codec, AVIF from Android 12 on, and
 * of raw files those with a preview inside that it knows. Not JPEG XL on any version.
 */
internal object AndroidDecode : ImageDecode<Bitmap> {
  /** A texture is never larger on either side; a picture that is, is scaled instead of failing to draw. */
  private const val LONGEST = 8_192

  /** Twice what the largest camera has. The time a picture takes goes with its pixels, and a small file may claim any number. */
  private const val MOST_PIXELS = 400_000_000L

  override fun decode(bytes: ByteArray, side: Int, isSquare: Boolean): Bitmap = try {
    val bitmap = decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), side, isSquare, MOST_PIXELS)
    // The decoder reports the preview it found inside, which is a JPEG.
    if (isRaw(bytes)) upright(bitmap) { ByteArrayInputStream(bytes) } else bitmap
  } catch (e: ImageDecoder.DecodeException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  } catch (e: IOException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  }

  /** One that moves by itself, a GIF or a WebP. Null for any other, of which there is nothing more to see. */
  fun animation(source: ImageDecoder.Source, side: Int): AnimatedImageDrawable? = try {
    ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
      val (width, height) = info.size.width to info.size.height
      if (width.toLong() * height > MOST_PIXELS) throw ImageError.Undecodable(info.mimeType)
      val scale = min(side / min(width, height).toDouble(), LONGEST / max(width, height).toDouble())
      if (scale < 1) decoder.setTargetSize(max(1, ceil(width * scale).toInt()), max(1, ceil(height * scale).toInt()))
    } as? AnimatedImageDrawable
  } catch (e: IOException) {
    throw ImageError.Undecodable(null, e)
  }

  /** Software, so that it can be drawn into a page. At least [side] pixels on the shorter side, if it has them. */
  fun decode(source: ImageDecoder.Source, side: Int, isSquare: Boolean, most: Long = Long.MAX_VALUE): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      val (width, height) = info.size.width to info.size.height
      if (width.toLong() * height > most) throw ImageError.Undecodable(info.mimeType)
      val shorter = min(width, height)
      var scale = min(1.0, side / shorter.toDouble())
      if (!isSquare) scale = min(scale, LONGEST / max(width, height).toDouble())
      val w = max(1, ceil(width * scale).toInt())
      val h = max(1, ceil(height * scale).toInt())
      if (scale < 1) decoder.setTargetSize(w, h)
      if (isSquare && w != h) {
        val s = min(w, h)
        decoder.crop = Rect((w - s) / 2, (h - s) / 2, (w - s) / 2 + s, (h - s) / 2 + s)
      }
    }

  /** The preview inside a raw file lies as the sensor had it, and its orientation is the raw file's. */
  fun upright(bitmap: Bitmap, open: () -> InputStream?): Bitmap {
    val orientation = try {
      open()?.use(::rawOrientation) ?: 1
    } catch (_: IOException) {
      1
    }
    val matrix = matrixOf(orientation) ?: return bitmap
    val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (turned !== bitmap) bitmap.recycle()
    return turned
  }

  private fun matrixOf(orientation: Int): Matrix? = when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
    ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
    ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { setRotate(-90f); postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(270f) }
    else -> null
  }
}
