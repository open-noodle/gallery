package de.opennoodle.gallery.proto

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/** Port of the MIT thumbhash decoder (Evan Wallace), same maths as native/crates/native_core. */
object ThumbHash {
  private fun u(h: ByteArray, i: Int) = h[i].toInt() and 255

  private fun rgb(l: Float, p: Float, q: Float): Int {
    val b = l - 2f / 3f * p
    val r = (3f * l - b + q) / 2f
    val g = r - q
    fun c(v: Float) = (255f * v.coerceIn(0f, 1f)).roundToInt()
    return (255 shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
  }

  /** Average colour straight from the DC terms: free, so it is ready before the first frame. */
  fun average(h: ByteArray): Int {
    if (h.size < 5) return 0xFF777777.toInt()
    val x = u(h, 0) or (u(h, 1) shl 8) or (u(h, 2) shl 16)
    return rgb((x and 63) / 63f, ((x shr 6) and 63) / 31.5f - 1f, ((x shr 12) and 63) / 31.5f - 1f)
  }

  fun decode(h: ByteArray, n: Int = 24): Bitmap? {
    if (h.size < 5) return null
    val h24 = u(h, 0) or (u(h, 1) shl 8) or (u(h, 2) shl 16)
    val h16 = u(h, 3) or (u(h, 4) shl 8)
    val lDc = (h24 and 63) / 63f
    val pDc = ((h24 shr 6) and 63) / 31.5f - 1f
    val qDc = ((h24 shr 12) and 63) / 31.5f - 1f
    val alpha = (h24 shr 23) != 0
    val landscape = (h16 shr 15) != 0
    val long = if (alpha) 5 else 7
    val short = h16 and 7
    if (short == 0) return null
    val lx = max(3, if (landscape) long else short)
    val ly = max(3, if (landscape) short else long)
    var ac = 0
    val start = if (alpha) 6 else 5
    fun channel(nx: Int, ny: Int, scale: Float): FloatArray? {
      val out = FloatArray(49)
      var j = 0
      for (cy in 0 until ny) {
        var cx = if (cy == 0) 1 else 0
        while (cx * ny < nx * (ny - cy)) {
          val at = start + (ac shr 1)
          if (at >= h.size) return null
          out[j++] = (((u(h, at) shr ((ac and 1) * 4)) and 15) / 7.5f - 1f) * scale
          ac++
          cx++
        }
      }
      return out
    }
    val lAc = channel(lx, ly, ((h24 shr 18) and 31) / 31f) ?: return null
    val pAc = channel(3, 3, ((h16 shr 3) and 63) / 63f * 1.25f) ?: return null
    val qAc = channel(3, 3, ((h16 shr 9) and 63) / 63f * 1.25f) ?: return null
    val ratio = if (landscape) long / short.toFloat() else short / long.toFloat()
    val w = max(1, (if (ratio > 1f) n.toFloat() else n * ratio).roundToInt())
    val hh = max(1, (if (ratio > 1f) n / ratio else n.toFloat()).roundToInt())
    val fx = Array(w) { x -> FloatArray(7) { c -> cos(PI / w * (x + .5) * c).toFloat() } }
    val fy = Array(hh) { y -> FloatArray(7) { c -> cos(PI / hh * (y + .5) * c).toFloat() * 2f } }
    fun sum(a: FloatArray, nx: Int, ny: Int, x: Int, y: Int): Float {
      var s = 0f
      var j = 0
      for (cy in 0 until ny) {
        var cx = if (cy == 0) 1 else 0
        while (cx * ny < nx * (ny - cy)) {
          s += a[j++] * fx[x][cx] * fy[y][cy]
          cx++
        }
      }
      return s
    }
    val px = IntArray(w * hh)
    for (y in 0 until hh) for (x in 0 until w) {
      px[y * w + x] = rgb(lDc + sum(lAc, lx, ly, x, y), pDc + sum(pAc, 3, 3, x, y), qDc + sum(qAc, 3, 3, x, y))
    }
    return Bitmap.createBitmap(px, w, hh, Bitmap.Config.ARGB_8888)
  }
}
