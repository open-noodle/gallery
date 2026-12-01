package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Generated JPEGs about the size of a thumbnail. Every cell decodes its own, as a library does, without a network. */
class Photos {
  private val jpegs: Array<ByteArray>
  private val colors: IntArray

  init {
    val random = Random(7)
    val bitmaps = Array(KINDS) { photo(random) }
    jpegs = Array(KINDS) { k -> ByteArrayOutputStream().also { bitmaps[k].compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray() }
    colors = IntArray(KINDS) { k -> Bitmap.createScaledBitmap(bitmaps[k], 1, 1, true).getPixel(0, 0) }
  }

  fun color(i: Int) = colors[kind(i)]

  fun jpeg(i: Int) = jpegs[kind(i)]

  /** At least [side] pixels on the short edge, if the photo has them. */
  fun decode(i: Int, side: Int, hardware: Boolean): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpegs[kind(i)]))) { d, info, _ ->
      d.allocator = if (hardware) ImageDecoder.ALLOCATOR_HARDWARE else ImageDecoder.ALLOCATOR_SOFTWARE
      val s = side / min(info.size.width, info.size.height).toFloat()
      if (s < 1f) d.setTargetSize(max(1, (info.size.width * s).toInt()), max(1, (info.size.height * s).toInt()))
    }

  private fun kind(i: Int) = ((i * 7919L) % KINDS).toInt()

  private fun photo(random: Random): Bitmap {
    val w = random.nextInt(256, 400)
    val h = random.nextInt(256, 400)
    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    fun color() = Color.HSVToColor(floatArrayOf(random.nextFloat() * 360, .2f + random.nextFloat() * .6f, .3f + random.nextFloat() * .7f))
    c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), color(), color(), Shader.TileMode.CLAMP) })
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    repeat(260) {
      p.color = color()
      p.alpha = 90
      c.drawCircle(random.nextFloat() * w, random.nextFloat() * h, 2 + random.nextFloat() * random.nextFloat() * 60, p)
    }
    return b
  }

  private companion object {
    const val KINDS = 64
  }
}
