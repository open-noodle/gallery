package de.opennoodle.gallery.proto

import kotlin.math.max

enum class Group { DAY, MONTH, YEAR }

/** Fixed-cell layout. Everything is arithmetic plus a binary search, so any row is O(log sections). */
class GridLayout(
  val lib: Library,
  width: Int,
  val cols: Int,
  gap: Float,
  val group: Group,
  val header: Float,
  topPad: Float,
  bottomPad: Float,
) {
  val cell = (width - gap * (cols - 1)) / cols
  val pitch = cell + gap
  val starts: IntArray
  val tops: DoubleArray
  val height: Double
  val sections get() = starts.size

  init {
    val s = IntArray(lib.size)
    var n = 0
    var last = Int.MIN_VALUE
    for (i in 0 until lib.size) {
      val k = when (group) {
        Group.DAY -> lib.day[i]
        Group.MONTH -> lib.month[i]
        Group.YEAR -> lib.month[i] / 12
      }
      if (k != last) {
        s[n++] = i
        last = k
      }
    }
    starts = s.copyOf(n)
    tops = DoubleArray(n)
    var y = topPad.toDouble()
    for (k in 0 until n) {
      tops[k] = y
      y += header + rows(k) * pitch.toDouble()
    }
    height = y + bottomPad
  }

  fun end(s: Int) = if (s + 1 < starts.size) starts[s + 1] else lib.size

  fun rows(s: Int) = (end(s) - starts[s] + cols - 1) / cols

  fun sectionOf(i: Int): Int = starts.binarySearch(i).let { if (it >= 0) it else -it - 2 }

  fun sectionAt(y: Double): Int = tops.binarySearch(y).let { if (it >= 0) it else max(0, -it - 2) }

  fun left(i: Int): Float = ((i - starts[sectionOf(i)]) % cols) * pitch

  fun top(i: Int): Double {
    val s = sectionOf(i)
    return tops[s] + header + ((i - starts[s]) / cols) * pitch.toDouble()
  }

  /** Nearest item to a content point; exact = true returns -1 for headers and empty cells. */
  fun at(x: Float, y: Double, exact: Boolean): Int {
    val s = sectionAt(y)
    val r = (y - tops[s] - header) / pitch
    val c = (x / pitch).toInt()
    if (exact && (r < 0 || c !in 0 until cols)) return -1
    val i = starts[s] + max(0, r.toInt()) * cols + c.coerceIn(0, cols - 1)
    if (exact && i >= end(s)) return -1
    return i.coerceIn(starts[s], end(s) - 1)
  }
}
