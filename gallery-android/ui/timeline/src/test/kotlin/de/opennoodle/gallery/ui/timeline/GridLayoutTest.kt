package de.opennoodle.gallery.ui.timeline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class GridLayoutTest {
  private fun day(text: String) = LocalDate.parse(text).toEpochDay().toInt()

  private val days = listOf("2025-03-05", "2025-03-05", "2025-03-04", "2025-02-28", "2024-12-31", "2024-12-31", "2024-12-31").map(::day)
  private val list = snapshotOf(LongArray(days.size) { it + 1L }) { days[it] }

  private fun layout(arrangement: Arrangement, period: Period, cols: Int = 3, lead: Int = 0, rtl: Boolean = false, header: Float = 50f) =
    GridLayout(list.size, 302, cols, 1f, period, arrangement, header, 100f, 40f, rtl, periodStarts(list, period), lead)

  @Test fun `periods start where the day, month or year changes`() {
    assertArrayEquals(intArrayOf(0, 2, 3, 4), periodStarts(list, Period.Day))
    assertArrayEquals(intArrayOf(0, 3, 4), periodStarts(list, Period.Month))
    assertArrayEquals(intArrayOf(0, 4), periodStarts(list, Period.Year))
  }

  @Test fun `the calendar is everybody's`() {
    for (day in -800_000..800_000 step 7) {
      val date = LocalDate.ofEpochDay(day.toLong())
      assertEquals("$date", date.year, periodOf(day, Period.Year))
      assertEquals("$date", date.year * 12 + date.monthValue - 1, periodOf(day, Period.Month))
    }
  }

  @Test fun `days before 1970 and month borders are periods of their own`() {
    val old = listOf("1970-01-01", "1969-12-31", "1969-12-01", "1969-11-30").map(::day)
    assertArrayEquals(intArrayOf(0, 1, 3), periodStarts(snapshotOf(LongArray(4) { it.toLong() }) { old[it] }, Period.Month))
  }

  @Test fun `cells fill the width and rows follow the sections`() {
    val layout = layout(Arrangement.Headings, Period.Day)
    assertEquals(100f, layout.cell)
    assertEquals(100.0, layout.tops[0], 0.0)
    assertEquals(150.0, layout.top(0), 0.0)
    assertEquals(101f, layout.left(1))
    // Two photos, one row, then the next heading.
    assertEquals(150.0 + 101 + 50, layout.top(2), 0.0)
    assertEquals(100.0 + 4 * 50 + 4 * 101 + 40, layout.height, 0.0)
  }

  @Test fun `a flow is one section and its periods are marks`() {
    val layout = layout(Arrangement.Flow, Period.Month, header = 0f)
    assertEquals(1, layout.sections)
    assertArrayEquals(intArrayOf(0, 3, 4), layout.marks)
    assertEquals(0, layout.markOf(2))
    assertEquals(1, layout.markOf(3))
    assertEquals(2, layout.markOf(6))
    assertEquals(4, layout.markEnd(1))
    assertEquals(7, layout.markEnd(2))
    assertEquals(100.0 + 2 * 101, layout.top(6), 0.0)
  }

  @Test fun `gaps are between sections only`() {
    val layout = layout(Arrangement.Gaps, Period.Year)
    assertEquals(100.0, layout.top(0), 0.0)
    assertEquals(100.0 + 2 * 101 + 50, layout.top(4), 0.0)
  }

  @Test fun `empty cells at the start put a photo into any column`() {
    val flow = layout(Arrangement.Flow, Period.Month, header = 0f)
    for (rtl in listOf(false, true)) for (position in 0 until 7) for (column in 0..2) {
      val base = layout(Arrangement.Flow, Period.Month, header = 0f, rtl = rtl)
      val moved = base.shifted(base.leadFor(position, column))
      assertEquals(column, moved.visual(position))
      assertEquals(column * 101f, moved.left(position))
      // And nobody is lost or shown twice.
      assertEquals((0 until 7).toSet(), (0 until 7).map { moved.at(moved.left(it) + 1, moved.top(it) + 1, true) }.toSet())
    }
    assertTrue(flow.shifted(0) === flow)
  }

  @Test fun `a point finds its photo, a heading and an empty cell find none`() {
    val layout = layout(Arrangement.Headings, Period.Day)
    for (i in 0 until list.size) assertEquals(i, layout.at(layout.left(i) + 50, layout.top(i) + 50, true))
    assertEquals(-1, layout.at(10f, 120.0, true))
    assertEquals(-1, layout.at(250f, layout.top(0) + 5, true))
    assertEquals(1, layout.at(250f, layout.top(0) + 5, false))
    assertEquals(0, layout.at(10f, -500.0, false))
    assertEquals(6, layout.at(290f, 1e7, false))
  }

  @Test fun `right to left mirrors the columns`() {
    val layout = layout(Arrangement.Headings, Period.Day, rtl = true)
    assertEquals(202f, layout.left(0))
    assertEquals(0, layout.at(250f, layout.top(0) + 5, true))
  }

  @Test fun `rows are counted through the sections`() {
    val layout = layout(Arrangement.Headings, Period.Day)
    assertEquals(listOf(0, 0, 1, 2, 3, 3, 3), (0 until 7).map(layout::rowOf))
  }

  @Test fun `an empty list has no sections and only its margins`() {
    val none = snapshotOf(LongArray(0)) { 0 }
    for (arrangement in Arrangement.entries) {
      val layout = GridLayout(0, 300, 3, 1f, Period.Day, arrangement, 10f, 100f, 40f, false, periodStarts(none, Period.Day))
      assertEquals(0, layout.sections)
      assertEquals(-1, layout.at(1f, 1.0, false))
    }
  }

  @Test fun `tiles per row means a density`() = assertEquals(listOf(0, 1, 2, 2, 3), (2..6).map(Levels::of))

  @Test fun `a phone has an odd number of columns at every level, so the middle one stays in the middle`() {
    // 1080 px at 2.625 is a 411 dp phone; 720 px at 2 a 360 dp one.
    assertEquals(listOf(1, 3, 5, 7, 11, 15, 37), (0..Levels.last).map { Levels.columns(it, 1080, 2.625f) })
    assertEquals(listOf(1, 3, 5, 7, 11, 15, 37), (0..Levels.last).map { Levels.columns(it, 720, 2f) })
  }

  @Test fun `a wider window has more columns, still odd and never fewer than a phone`() {
    for (width in listOf(600, 800, 1280, 2000)) {
      val columns = (0..Levels.last).map { Levels.columns(it, (width * 2.625f).toInt(), 2.625f) }
      assertTrue("$width: $columns", columns.all { it % 2 == 1 })
      assertTrue("$width: $columns", columns.zip(listOf(1, 3, 5, 7, 11, 15, 37)).all { (n, phone) -> n >= phone })
      assertTrue("$width: $columns", columns.zipWithNext().all { (a, b) -> b > a })
    }
    assertEquals(3, Levels.columns(0, (1280 * 2.625f).toInt(), 2.625f))
  }
}
