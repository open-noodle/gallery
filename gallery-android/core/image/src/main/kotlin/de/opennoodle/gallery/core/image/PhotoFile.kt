package de.opennoodle.gallery.core.image

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A photo in a file, to draw on: upright, in sRGB with 8 bits a channel, and without what is brighter than white (a gain map), which
 * the colours drawn on it would no longer fit. Raw files are the preview inside them, as everywhere in the app.
 */
class PhotoFile private constructor(
  val picture: Bitmap,
  /** Of the whole photo, upright. */
  val width: Int,
  val height: Int,
) {
  companion object {
    /** Not even opened: a small file may claim any number. */
    private const val MOST_PIXELS = 250_000_000L

    /** At most [longest] pixels on its longer side. Throws where it is no picture this phone can read. */
    fun open(file: File, longest: Int): PhotoFile {
      val bytes = RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
      var width = 0
      var height = 0
      val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
        width = info.size.width
        height = info.size.height
        if (width.toLong() * height > MOST_PIXELS) throw TooLarge()
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = true
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        val scale = longest / max(width, height).toDouble()
        if (scale < 1) decoder.setTargetSize(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
      }
      val head = ByteArray(HEAD).also { head -> file.inputStream().use { it.read(head) } }
      val upright = if (isRaw(head)) AndroidDecode.upright(decoded, file::inputStream) else decoded
      if (Build.VERSION.SDK_INT >= 34) upright.gainmap = null
      // Sixteen bits a channel stay sixteen until they are copied.
      val plain = if (upright.isMutable && upright.config == Bitmap.Config.ARGB_8888) upright
      else (upright.copy(Bitmap.Config.ARGB_8888, true) ?: throw IOException("no room for a photo")).also { upright.recycle() }
      val isTurned = (plain.width > plain.height) != (width > height) && upright !== decoded
      return if (isTurned) PhotoFile(plain, height, width) else PhotoFile(plain, width, height)
    }

    private const val HEAD = 32
  }

  /** Out of the decoder's own callback, which lets only these pass. */
  private class TooLarge : RuntimeException("more pixels than a photo has")
}
