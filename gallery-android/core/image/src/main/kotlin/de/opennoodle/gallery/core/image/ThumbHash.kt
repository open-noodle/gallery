package de.opennoodle.gallery.core.image

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/** A decoded thumbhash: opaque ARGB, row by row. */
class HashPixels(val width: Int, val height: Int, val argb: IntArray)

/**
 * The decoder of thumbhash, which is Copyright (c) 2023 Evan Wallace, under the MIT license
 * (https://github.com/evanw/thumbhash). [side] is the longer one; transparency is dropped.
 */
fun decodeThumbHash(hash: ByteArray, side: Int = 24): HashPixels? {
  fun at(i: Int) = hash[i].toInt() and 255
  if (hash.size < 5) return null
  val header24 = at(0) or (at(1) shl 8) or (at(2) shl 16)
  val header16 = at(3) or (at(4) shl 8)
  val lDc = (header24 and 63) / 63f
  val pDc = ((header24 shr 6) and 63) / 31.5f - 1f
  val qDc = ((header24 shr 12) and 63) / 31.5f - 1f
  val hasAlpha = header24 shr 23 != 0
  val isLandscape = header16 shr 15 != 0
  val long = if (hasAlpha) 5 else 7
  val short = header16 and 7
  if (short == 0) return null
  val lx = max(3, if (isLandscape) long else short)
  val ly = max(3, if (isLandscape) short else long)
  var next = 0
  val start = if (hasAlpha) 6 else 5
  fun channel(nx: Int, ny: Int, scale: Float): FloatArray? {
    val out = FloatArray(49)
    var j = 0
    for (cy in 0 until ny) {
      var cx = if (cy == 0) 1 else 0
      while (cx * ny < nx * (ny - cy)) {
        val i = start + (next shr 1)
        if (i >= hash.size) return null
        out[j++] = (((at(i) shr ((next and 1) * 4)) and 15) / 7.5f - 1f) * scale
        next++
        cx++
      }
    }
    return out
  }
  val lAc = channel(lx, ly, ((header24 shr 18) and 31) / 31f) ?: return null
  val pAc = channel(3, 3, ((header16 shr 3) and 63) / 63f * 1.25f) ?: return null
  val qAc = channel(3, 3, ((header16 shr 9) and 63) / 63f * 1.25f) ?: return null
  val ratio = if (isLandscape) long / short.toFloat() else short / long.toFloat()
  val width = max(1, (if (ratio > 1f) side.toFloat() else side * ratio).roundToInt())
  val height = max(1, (if (ratio > 1f) side / ratio else side.toFloat()).roundToInt())
  val fx = Array(width) { x -> FloatArray(7) { c -> cos(PI / width * (x + .5) * c).toFloat() } }
  val fy = Array(height) { y -> FloatArray(7) { c -> cos(PI / height * (y + .5) * c).toFloat() * 2f } }
  fun sum(ac: FloatArray, nx: Int, ny: Int, x: Int, y: Int): Float {
    var out = 0f
    var j = 0
    for (cy in 0 until ny) {
      var cx = if (cy == 0) 1 else 0
      while (cx * ny < nx * (ny - cy)) {
        out += ac[j++] * fx[x][cx] * fy[y][cy]
        cx++
      }
    }
    return out
  }
  fun channel(value: Float) = (255f * value.coerceIn(0f, 1f)).roundToInt()
  val argb = IntArray(width * height)
  for (y in 0 until height) for (x in 0 until width) {
    val l = lDc + sum(lAc, lx, ly, x, y)
    val p = pDc + sum(pAc, 3, 3, x, y)
    val q = qDc + sum(qAc, 3, 3, x, y)
    val b = l - 2f / 3f * p
    val r = (3f * l - b + q) / 2f
    argb[y * width + x] = (0xff shl 24) or (channel(r) shl 16) or (channel(r - q) shl 8) or channel(b)
  }
  return HashPixels(width, height, argb)
}
