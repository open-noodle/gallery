package de.opennoodle.gallery.core.image

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.PreferredColorConfig
import com.awxkee.jxlcoder.ScaleMode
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
 * of raw files those with a preview inside that it knows. JPEG XL is decoded by `JxlCoder`.
 */
object AndroidDecode : ImageDecode<Bitmap> {
  /** A texture is never larger on either side; a picture that is, is scaled instead of failing to draw. */
  private const val LONGEST = 8_192

  /** Twice what the largest camera has. The time a picture takes goes with its pixels, and a small file may claim any number. */
  private const val MOST_PIXELS = 400_000_000L

  override fun decode(bytes: ByteArray, side: Int, isSquare: Boolean): Bitmap = if (formatOf(bytes) == "image/jxl") {
    decodeJxl(bytes, side, isSquare)
  } else try {
    val bitmap = decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), side, isSquare, MOST_PIXELS)
    // The decoder reports the preview it found inside, which is a JPEG.
    if (isRaw(bytes)) upright(bitmap) { ByteArrayInputStream(bytes) } else bitmap
  } catch (e: ImageDecoder.DecodeException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  } catch (e: IOException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  }

  /** By the longest side, for a picture shown at a size the screen has set. */
  fun decode(bytes: ByteArray, most: Int): Bitmap = if (formatOf(bytes) == "image/jxl") {
    decodeJxl(bytes, most)
  } else try {
    decodeByLongest(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), most)
  } catch (e: ImageDecoder.DecodeException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  } catch (e: IOException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  }

  private fun decodeByLongest(source: ImageDecoder.Source, most: Int): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      val (width, height) = info.size.width to info.size.height
      if (width.toLong() * height > MOST_PIXELS) throw ImageError.Undecodable(info.mimeType)
      val (w, h) = longestTargetSize(width, height, most)
      if (w < width || h < height) decoder.setTargetSize(w, h)
    }

  private fun decodeJxl(bytes: ByteArray, most: Int): Bitmap {
    val size = try {
      JxlCoder.getSize(bytes)
    } catch (_: RuntimeException) {
      null
    } ?: throw ImageError.Undecodable("image/jxl")
    if (size.width <= 0 || size.height <= 0 || size.width.toLong() * size.height > MOST_PIXELS) {
      throw ImageError.Undecodable("image/jxl")
    }
    val (w, h) = longestTargetSize(size.width, size.height, most)
    return try {
      JxlCoder.decodeSampled(bytes, w, h, PreferredColorConfig.DEFAULT, ScaleMode.RESIZE)
    } catch (e: RuntimeException) {
      throw ImageError.Undecodable("image/jxl", e)
    }
  }

  private fun decodeJxl(bytes: ByteArray, side: Int, isSquare: Boolean): Bitmap {
    val size = try {
      JxlCoder.getSize(bytes)
    } catch (_: RuntimeException) {
      null
    } ?: throw ImageError.Undecodable("image/jxl")
    if (size.width <= 0 || size.height <= 0 || size.width.toLong() * size.height > MOST_PIXELS) {
      throw ImageError.Undecodable("image/jxl")
    }
    val (w, h) = targetSize(size.width, size.height, side, isSquare)
    val decoded = try {
      JxlCoder.decodeSampled(bytes, w, h, PreferredColorConfig.DEFAULT, ScaleMode.RESIZE)
    } catch (e: RuntimeException) {
      throw ImageError.Undecodable("image/jxl", e)
    }
    if (!isSquare || decoded.width == decoded.height) return decoded
    val s = min(decoded.width, decoded.height)
    val cropped = Bitmap.createBitmap(decoded, (decoded.width - s) / 2, (decoded.height - s) / 2, s, s)
    if (cropped !== decoded) decoded.recycle()
    return cropped
  }

  /** Software, so that it can be drawn into a page. At least [side] pixels on the shorter side, if it has them. */
  fun decode(source: ImageDecoder.Source, side: Int, isSquare: Boolean, most: Long = Long.MAX_VALUE): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      val (width, height) = info.size.width to info.size.height
      if (width.toLong() * height > most) throw ImageError.Undecodable(info.mimeType)
      val (w, h) = targetSize(width, height, side, isSquare)
      if (w < width || h < height) decoder.setTargetSize(w, h)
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

  internal fun targetSize(width: Int, height: Int, side: Int, isSquare: Boolean): Pair<Int, Int> {
    var scale = min(1.0, side / min(width, height).toDouble())
    if (!isSquare) scale = min(scale, LONGEST / max(width, height).toDouble())
    return max(1, ceil(width * scale).toInt()) to max(1, ceil(height * scale).toInt())
  }

  internal fun longestTargetSize(width: Int, height: Int, most: Int): Pair<Int, Int> {
    val scale = min(1.0, most / max(width, height).toDouble())
    return max(1, ceil(width * scale).toInt()) to max(1, ceil(height * scale).toInt())
  }
}
