package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.bench.pure.PureBenchmark
import org.junit.Test
import java.util.SplittableRandom

/** What every screen does with every new snapshot. Off the main thread, but a patch has 16 ms in all (spec 9). */
class SnapshotBenchmark {
  private fun index(size: Int, without: Int = -1): IndexSnapshot {
    val random = SplittableRandom(1)
    val keys = LongArray(size) { (size - it).toLong() * 2 }.filterIndexed { i, _ -> i != without }.toLongArray()
    val days = IntArray(keys.size) { 20_000 - it / (1 + random.nextInt(20)) }.sortedDescending().toIntArray()
    val starts = days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray()
    return IndexSnapshot(1, keys.size, null, keys, days, IntArray(keys.size), IntArray(keys.size) { TileFlags.ON_SERVER }, starts)
  }

  private val before = index(200_000)
  private val after = index(200_000, without = 120_000)

  @Test
  fun `the diff of 200,000 rows`() = PureBenchmark().assertWithin("diff", 60.0) { SnapshotDiff.between(before, after) }

  @Test
  fun `an anchor that is gone`() {
    val anchor = before.anchorAt(120_000, 0)
    PureBenchmark().assertWithin("anchor", 25.0) { after.positionOf(anchor, before) }
  }

  @Test
  fun `500 rows out of 200,000`() {
    val gone = List(500) { before.keyLow(it * 400) }.toSet()
    PureBenchmark().assertWithin("500 rows out", 25.0) { before.without(2, gone) }
  }

  @Test
  fun `what can be done with 10,000 photos`() {
    val photos = List(10_000) { photo("photo $it", owner = if (it % 3 == 0) "peer" else "me", favorite = it % 2 == 0) }
    PureBenchmark().assertWithin("actions of 10,000", 25.0) { offeredActions(photos, Surface.Photos(), flutter()) }
  }

  @Test
  fun `a day among thousands`() = PureBenchmark().assertWithin("1,000 days", 5.0) { repeat(1_000) { after.positionOfDay(18_000 + it) } }

  @Test
  fun `the diff grows with the rows`() =
    PureBenchmark().assertGrowth("diff", 20_000, 200_000, atMost = 25.0) { size -> SnapshotDiff.between(if (size == 200_000) before else small, if (size == 200_000) after else smallAfter) }

  private val small = index(20_000)
  private val smallAfter = index(20_000, without = 12_000)
}
