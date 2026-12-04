package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowSuccessors
import java.time.LocalDate
import kotlin.random.Random

/** Rows [keys], newest first, with [day] of each. */
fun snapshotOf(keys: LongArray, flags: IntArray? = null, version: Long = 1, successors: RowSuccessors = RowSuccessors.None, day: (Int) -> Int): IndexSnapshot {
  val days = IntArray(keys.size, day)
  val starts = days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray()
  return IndexSnapshot(version, keys.size, null, keys, days, IntArray(keys.size) { 0xff000000.toInt() or ((keys[it] * 2_654_435_761L).toInt() and 0xffffff or 0x303030) }, flags ?: IntArray(keys.size) { 32 }, starts, successors = successors)
}

/** The same photos, each of a shape out of [shapes] in turn (height over width times 4096, 0 unknown). */
fun IndexSnapshot.shaped(shapes: ShortArray = SHAPES): IndexSnapshot =
  IndexSnapshot(version, size, null, LongArray(size, ::keyLow), days, colors, flags, sectionStarts, order, successors, ShortArray(size) { shapes[it % shapes.size] })

/** Wide, tall, unknown, square, a panorama and twice as tall as wide. */
val SHAPES = shortArrayOf(3072, 6144, 0, 4096, 1024, 8192)

/** [size] photos over years, a few to a few hundred a day. */
fun photos(size: Int, seed: Int = 3): IndexSnapshot {
  val random = Random(seed)
  val days = IntArray(size)
  var day = LocalDate.of(2026, 11, 20).toEpochDay().toInt()
  var left = 0
  for (i in 0 until size) {
    if (left == 0) {
      left = 1 + random.nextInt(60)
      day -= 1 + random.nextInt(4)
    }
    left--
    days[i] = day
  }
  return snapshotOf(LongArray(size) { size - it.toLong() }) { days[it] }
}

val PHONE = GridMetrics(1080, 2400, 2.625f, topInset = 80f, bottomInset = 60f, head = 220f, foot = 315f)
val TABLET = GridMetrics(1600, 2560, 2.0f, topInset = 60f, bottomInset = 40f, head = 168f, foot = 240f)
