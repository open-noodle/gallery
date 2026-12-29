package de.opennoodle.gallery.ui.timeline.overview

import de.opennoodle.gallery.bench.pure.PureBenchmark
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverviewIndexTest {
  private fun Span.told() = "$year-${monthOfYear + 1}: $start..<$end"

  @Test fun `months and years are the runs of the list, whatever its days`() {
    val list = listOf(intArrayOf(day(2025, 3, 9), day(2025, 3, 9), day(2025, 3, 1), day(2025, 1, 4), day(2024, 12, 31), day(2024, 12, 2)))
    val index = OverviewIndex.of(list)
    assertEquals(listOf("2025-3: 0..<3", "2025-1: 3..<4", "2024-12: 4..<6"), index.months.map { it.told() })
    assertEquals(listOf("2025-1: 0..<4", "2024-1: 4..<6"), index.years.map { it.told() })
    assertEquals(0..1, index.monthsOf(0))
    assertEquals(2..2, index.monthsOf(1))
  }

  @Test fun `the same month of another year is another month`() {
    val index = OverviewIndex.of(listOf(intArrayOf(day(2025, 3), day(2024, 3))))
    assertEquals(2, index.months.size)
  }

  @Test fun `an empty list has none`() {
    val index = OverviewIndex.of(listOf(IntArray(0)))
    assertEquals(0, index.months.size)
    assertEquals(0, index.years.size)
    assertEquals(-1, index.monthAt(0))
  }

  @Test fun `one photo is a month and a year`() {
    val index = OverviewIndex.of(listOf(intArrayOf(day(1999, 12, 31))))
    assertEquals("1999-12: 0..<1", index.months.single().told())
    assertEquals(0, index.covers.single())
    assertEquals(0..0, index.monthsOf(0))
  }

  @Test fun `oldest first, as an album may be, is the same the other way around`() {
    val list = listOf(intArrayOf(day(2024, 1), day(2024, 12), day(2025, 2)), order = TimelineOrder.OldestFirst)
    val index = OverviewIndex.of(list)
    assertEquals(listOf(2024, 2025), index.years.map { it.year })
    assertEquals(listOf(0, 11, 1), index.months.map { it.monthOfYear })
  }

  @Test fun `before 1970 and in year 1 days fall into their months`() {
    val index = OverviewIndex.of(listOf(intArrayOf(day(1969, 12, 31), day(1, 1, 1))))
    assertEquals(listOf("1969-12: 0..<1", "1-1: 1..<2"), index.months.map { it.told() })
  }

  @Test fun `every position finds its month and year`() {
    val index = OverviewIndex.of(months(2025, 2021))
    for ((m, span) in index.months.withIndex()) for (i in listOf(span.start, span.end - 1)) {
      assertEquals(m, index.monthAt(i))
      assertTrue(i in index.years[index.yearAt(i)])
      assertEquals(span.year, index.years[index.yearAt(i)].year)
    }
    assertEquals(-1, index.monthAt(index.snapshot.size))
  }

  @Test fun `a card shows the whole of its month, a photo of each part`() {
    val index = OverviewIndex.of(listOf(IntArray(100) { day(2025, 3, 31 - it * 30 / 100) }))
    val picks = index.picks(0, 4)
    assertEquals(4, picks.size)
    picks.forEachIndexed { k, at -> assertTrue("$k: $at", at in k * 25 until (k + 1) * 25) }
  }

  @Test fun `a month with fewer photos than tiles shows each once`() {
    val index = OverviewIndex.of(listOf(IntArray(3) { day(2025, 3) }))
    assertArrayEquals(intArrayOf(0, 1, 2), index.picks(0, 4))
    assertArrayEquals(intArrayOf(0, 1, 2), index.picks(0, 12))
  }

  @Test fun `the cover is the most colorful photo, and a poster only among nothing better`() {
    val gray = 0xff777777.toInt()
    val red = 0xffa02020.toInt()
    val dull = 0xff776655.toInt()
    fun cover(colors: IntArray, flags: IntArray = IntArray(colors.size) { 32 }) =
      OverviewIndex.of(listOf(IntArray(colors.size) { day(2025, 3) }, colors = colors, flags = flags)).covers.single()
    assertEquals(1, cover(intArrayOf(gray, red, gray)))
    assertEquals(1, cover(intArrayOf(gray, dull)))
    assertEquals(0, cover(intArrayOf(gray, dull), intArrayOf(32, 32 or TileFlags.VIDEO)))
    assertEquals(0, cover(intArrayOf(gray, gray), intArrayOf(32, 32 or TileFlags.VIDEO)))
    assertEquals(2, cover(intArrayOf(0, 0, gray)))
  }

  @Test fun `a photo that comes in new leaves the covers of old months and, mostly, of its own`() {
    fun list(extra: Int): de.opennoodle.gallery.core.api.IndexSnapshot {
      val days = IntArray(extra) { day(2025, 6, 30) } + IntArray(900) { day(2025, 6, 28 - it * 27 / 900) } + IntArray(400) { day(2025, 5, 28) }
      return listOf(days, colors = IntArray(days.size) { i -> if (i < extra) 0xff808080.toInt() else color(days.size - i.toLong()) })
    }
    val before = OverviewIndex.of(list(0))
    val after = OverviewIndex.of(list(3))
    fun OverviewIndex.row(position: Int) = snapshot.keyLow(position)
    assertEquals(before.row(before.covers[0]), after.row(after.covers[0]))
    assertEquals(before.row(before.picks(0, 1)[0]), after.row(after.picks(0, 1)[0]))
    assertEquals(before.picks(1, 4).map(before::row), after.picks(1, 4).map(after::row))
  }

  @Test fun `days of a month with how many photos and the first of each`() {
    val index = OverviewIndex.of(listOf(intArrayOf(day(2024, 2, 29), day(2024, 2, 29), day(2024, 2, 1), day(2024, 1, 31))))
    val days = index.days(0)
    assertEquals(29, days.size)
    assertEquals(2, days.counts[29])
    assertEquals(0, days.firsts[29])
    assertEquals(2, days.firsts[1])
    assertEquals(-1, days.firsts[2])
    assertEquals(3, OverviewIndex.of(index.snapshot).days(1).firsts[31])
  }

  /** Seen for a moment where Months or Years stood when a search by relevance began. */
  @Test fun `a ranked list, whose days are in no order, has its days in the months they are of`() {
    val ranked = OverviewIndex.of(listOf(intArrayOf(day(2024, 6, 3), day(2024, 5, 1), day(2024, 5, 31), day(2023, 1, 2), day(2024, 6, 3)), order = TimelineOrder.Ranked))
    assertEquals(listOf(1, 2, 1, 1), ranked.months.indices.map { ranked.days(it).counts.sum() })
  }

  @Test fun `200,000 photos are soon told apart`() {
    val list = months(2025, 1995) { _, _ -> 540 }
    assertTrue(list.size > 200_000)
    PureBenchmark().assertWithin("overview index", 400.0) { OverviewIndex.of(list) }
  }
}
