package de.opennoodle.gallery.bench.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JankSummaryTest {
  @Test
  fun `a visit without frames says nothing`() = assertNull(JankSummary().text())

  @Test
  fun `smooth frames count, and only janky ones are blamed and timed`() {
    val s = JankSummary()
    s.add(isJank = false, nanos = 900_000_000, states = listOf("scroll=idle"))
    s.add(isJank = true, nanos = 40_000_000, states = listOf("scroll=fling"))
    s.add(isJank = true, nanos = 30_000_000, states = listOf("scroll=fling", "activity=Main"))
    assertEquals("2 of 3 frames, worst 40 ms: scroll=fling 2, activity=Main 1", s.text())
  }
}
