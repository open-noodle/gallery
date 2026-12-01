package de.opennoodle.gallery.proto

import java.time.LocalDate

/** The whole library as parallel arrays, newest first. 200k rows is a few MB and costs nothing to scroll. */
class Library(
  val id: Array<String>,
  val day: IntArray,
  val minute: IntArray,
  val ratio: FloatArray,
  val video: BooleanArray,
  val hash: Array<ByteArray?>,
  val place: Array<String?>,
) {
  val size get() = id.size
  val color = IntArray(id.size) { i -> hash[i]?.let(ThumbHash::average) ?: 0xFF777777.toInt() }

  /** year * 12 + month - 1 */
  val month = IntArray(id.size)

  init {
    var lastDay = Int.MIN_VALUE
    var lastMonth = 0
    for (i in 0 until size) {
      if (day[i] != lastDay) {
        lastDay = day[i]
        val d = LocalDate.ofEpochDay(lastDay.toLong())
        lastMonth = d.year * 12 + d.monthValue - 1
      }
      month[i] = lastMonth
    }
  }

  fun date(i: Int): LocalDate = LocalDate.ofEpochDay(day[i].toLong())

  /** Scale test: the same photos spread over many years. Every row still loads and decodes on its own. */
  fun inflate(n: Int): Library {
    val src = IntArray(n) { ((it.toLong() * 7919L) % size).toInt() }
    val days = IntArray(n)
    var d = LocalDate.now().toEpochDay().toInt()
    var left = 0
    var seed = 12345
    for (i in 0 until n) {
      if (left == 0) {
        seed = seed * 1103515245 + 12345
        val r = (seed ushr 16) and 0x7fff
        left = if (r % 11 == 0) 120 + r % 180 else 2 + r % 22
        d -= 1 + (if (r % 7 == 0) 2 else 0)
      }
      days[i] = d
      left--
    }
    return Library(
      Array(n) { id[src[it]] }, days, IntArray(n) { minute[src[it]] }, FloatArray(n) { ratio[src[it]] },
      BooleanArray(n) { video[src[it]] }, Array(n) { hash[src[it]] }, Array(n) { place[src[it]] },
    )
  }
}
