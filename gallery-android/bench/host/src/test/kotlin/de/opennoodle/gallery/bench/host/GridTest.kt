package de.opennoodle.gallery.bench.host

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GridTest {
  private val days = sampleDays(5_000)
  private val grid = Grid(days, 1, 1080, 7, 4f, 100f, 50f)

  @Test
  fun `the levels have the prototype's columns on its two devices`() {
    assertArrayEquals(intArrayOf(2, 3, 4, 7, 11, 19), Grid.columns(411f))
    assertArrayEquals(intArrayOf(4, 6, 8, 13, 22, 36), Grid.columns(800f))
  }

  @Test
  fun `the library is the same every time, newest first`() {
    assertArrayEquals(days, sampleDays(5_000))
    assertTrue(days.asList().zipWithNext().all { (a, b) -> a >= b })
  }

  @Test
  fun `every cell is found again where it is laid out`() {
    for (i in days.indices) assertEquals(i, grid.at(grid.left(i) + grid.cell / 2, grid.top(i) + grid.cell / 2))
  }

  @Test
  fun `a section holds one day, and they cover everything`() {
    var next = 0
    for (s in 0 until grid.sections) {
      assertEquals(next, grid.start(s))
      assertEquals(1, (grid.start(s) until grid.end(s)).map { days[it] }.distinct().size)
      next = grid.end(s)
    }
    assertEquals(days.size, next)
  }
}
