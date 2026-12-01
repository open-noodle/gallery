package de.opennoodle.gallery.bench.host

import kotlin.math.max
import kotlin.math.roundToInt

/** Days of the cells, newest first, the same on every device and in every run. */
fun sampleDays(count: Int): IntArray {
  val days = IntArray(count)
  var day = 20_000
  var left = 0
  var seed = 12345
  for (i in 0 until count) {
    if (left == 0) {
      seed = seed * 1103515245 + 12345
      val r = (seed ushr 16) and 0x7fff
      left = if (r % 11 == 0) 120 + r % 180 else 2 + r % 22
      day -= 1 + (if (r % 7 == 0) 2 else 0)
    }
    days[i] = day
    left--
  }
  return days
}

/** The prototype's fixed-cell layout: arithmetic plus a binary search over sections of [span] days. */
class Grid(val days: IntArray, span: Int, width: Int, val cols: Int, gap: Float, val header: Float, pad: Float) {
  val cell = (width - gap * (cols - 1)) / cols
  val pitch = cell + gap
  private val starts: IntArray
  private val tops: DoubleArray
  val height: Double
  val sections get() = starts.size

  init {
    var n = 0
    val found = IntArray(days.size)
    for (i in days.indices) if (i == 0 || days[i] / span != days[i - 1] / span) found[n++] = i
    starts = found.copyOf(n)
    tops = DoubleArray(n)
    var y = pad.toDouble()
    for (s in 0 until n) {
      tops[s] = y
      y += header + rows(s) * pitch.toDouble()
    }
    height = y + pad
  }

  fun start(s: Int) = starts[s]

  fun end(s: Int) = if (s + 1 < starts.size) starts[s + 1] else days.size

  fun rows(s: Int) = (end(s) - starts[s] + cols - 1) / cols

  /** Where the cells of section [s] begin, below its header. */
  fun cellsTop(s: Int) = tops[s] + header

  fun sectionOf(i: Int): Int = starts.binarySearch(i).let { if (it >= 0) it else -it - 2 }

  fun sectionAt(y: Double): Int = tops.binarySearch(y).let { if (it >= 0) it else max(0, -it - 2) }

  fun left(i: Int): Float = ((i - starts[sectionOf(i)]) % cols) * pitch

  fun top(i: Int): Double = sectionOf(i).let { cellsTop(it) + ((i - starts[it]) / cols) * pitch.toDouble() }

  /** The cell nearest to a content point. */
  fun at(x: Float, y: Double): Int {
    val s = sectionAt(y)
    val row = max(0, ((y - cellsTop(s)) / pitch).toInt())
    val col = (x / pitch).toInt().coerceIn(0, cols - 1)
    return (starts[s] + row * cols + col).coerceIn(starts[s], end(s) - 1)
  }

  companion object {
    /** Days, months and years, coarser as the cells get smaller. */
    val spans = intArrayOf(1, 1, 1, 30, 30, 365)

    /** The prototype's six levels: 2, 3, 4, 7, 11 and 19 columns on its phone. */
    fun columns(widthDp: Float): IntArray = floatArrayOf(200f, 135f, 100f, 60f, 37f, 22f).map { max(2, (widthDp / it).roundToInt()) }.toIntArray()
  }
}
