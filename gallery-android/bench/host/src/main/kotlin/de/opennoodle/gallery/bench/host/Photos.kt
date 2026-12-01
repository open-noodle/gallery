package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** Generated JPEGs about the size of a thumbnail, as the server would send them. Every photo decodes its own, as a library does. */
class Photos {
  private val jpegs: Array<ByteArray>
  private val colors: IntArray

  init {
    val random = Random(7)
    val bitmaps = Array(KINDS) { photo(random) }
    jpegs = Array(KINDS) { k -> ByteArrayOutputStream().also { bitmaps[k].compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray() }
    colors = IntArray(KINDS) { k -> Bitmap.createScaledBitmap(bitmaps[k], 1, 1, true).getPixel(0, 0) }
  }

  fun color(key: Long) = colors[kind(key)]

  fun jpeg(key: Long) = jpegs[kind(key)]

  private fun kind(key: Long) = Math.floorMod(key * 7919L, KINDS.toLong()).toInt()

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
