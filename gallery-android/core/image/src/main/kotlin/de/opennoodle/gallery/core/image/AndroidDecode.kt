package de.opennoodle.gallery.core.image

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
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

  override fun decode(bytes: ByteArray, side: Int, isSquare: Boolean): Bitmap = try {
    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
    var mime: String? = null
    val bitmap = decode(source, side, isSquare) { mime = it }
    if (isRaw(mime)) upright(bitmap) { ByteArrayInputStream(bytes) } else bitmap
  } catch (e: ImageDecoder.DecodeException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  } catch (e: IOException) {
    throw ImageError.Undecodable(formatOf(bytes), e)
  }

  /** Software, so that it can be drawn into a page. At least [side] pixels on the shorter side, if it has them. */
  fun decode(source: ImageDecoder.Source, side: Int, isSquare: Boolean, onMime: (String) -> Unit = {}): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
      onMime(info.mimeType)
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      val (width, height) = info.size.width to info.size.height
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

  fun isRaw(mime: String?) = mime != null && (mime.startsWith("image/x-") || mime == "image/dng")

  /** The preview inside a raw file lies as the sensor had it, and its orientation is the raw file's. */
  fun upright(bitmap: Bitmap, open: () -> InputStream?): Bitmap {
    val orientation = try {
      open()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } ?: 1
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

/** The format by its first bytes, to say what it was that could not be shown. */
internal fun formatOf(bytes: ByteArray): String? {
  fun at(offset: Int, text: String) = bytes.size >= offset + text.length && text.indices.all { bytes[offset + it] == text[it].code.toByte() }
  return when {
    bytes.size > 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() -> "image/jpeg"
    bytes.size > 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0x0a.toByte() -> "image/jxl"
    at(4, "JXL ") -> "image/jxl"
    at(1, "PNG") -> "image/png"
    at(0, "GIF8") -> "image/gif"
    at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
    at(4, "ftypavif") || at(4, "ftypavis") -> "image/avif"
    at(4, "ftypheic") || at(4, "ftypheix") || at(4, "ftypmif1") || at(4, "ftyphevc") -> "image/heic"
    at(4, "ftypcrx") -> "image/x-canon-cr3"
    at(0, "FUJIFILM") -> "image/x-fuji-raf"
    at(0, "II*") || at(0, "MM") -> "image/tiff"
    at(0, "BM") -> "image/bmp"
    else -> null
  }
}
