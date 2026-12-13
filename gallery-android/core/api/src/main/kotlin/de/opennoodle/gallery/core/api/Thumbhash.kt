package de.opennoodle.gallery.core.api

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The average color of a thumbhash as opaque ARGB, or 0 (which is never a color here) when there is none to be had. */
fun thumbhashColor(hash: ByteArray?): Int {
  if (hash == null || hash.size < 5) return 0
  fun at(i: Int) = hash[i].toInt() and 0xff
  val header = at(0) or (at(1) shl 8) or (at(2) shl 16)
  val l = (header and 63) / 63f
  val p = ((header shr 6) and 63) / 31.5f - 1f
  val q = ((header shr 12) and 63) / 31.5f - 1f
  val b = l - 2f / 3f * p
  val r = (3f * l - b + q) / 2f
  val g = r - q
  fun channel(value: Float) = (max(0f, min(1f, value)) * 255f).roundToInt()
  return (0xff shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}
