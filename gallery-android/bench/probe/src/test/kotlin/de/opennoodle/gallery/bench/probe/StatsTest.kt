package de.opennoodle.gallery.bench.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsTest {
  private fun log(vararg totals: Float) = FrameLog(4).apply { for (t in totals) add(t, 0f, t / 2, 0f, 0f, 0f, 0f) }

  @Test
  fun `the middle, the 95th percentile and the worst of unsorted frames`() {
    val frames = log(*FloatArray(100) { (100 - it).toFloat() }).take()
    assertEquals(Spread(51f, 95f, 100f), frames.spread(FrameLog.TOTAL))
    assertEquals(Spread(25.5f, 47.5f, 50f), frames.spread(FrameLog.UI))
  }

  @Test
  fun `frames over a limit are strictly over it`() {
    val frames = log(33f, 33.1f, 100f, 100.5f).take()
    assertEquals(3, frames.over(33f))
    assertEquals(1, frames.over(100f))
  }

  @Test
  fun `no frames is zero everywhere, not a crash and not a pass`() {
    val frames = FrameLog().take()
    assertEquals(0, frames.count)
    assertEquals(Spread(0f, 0f, 0f), frames.spread(FrameLog.TOTAL))
  }

  @Test
  fun `taking empties the log, and it grows past its first size`() {
    val log = FrameLog(2)
    repeat(5) { log.add(it.toFloat(), 0f, 0f, 0f, 0f, 0f, 0f) }
    assertEquals(5, log.take().count)
    assertEquals(0, log.take().count)
  }

  @Test
  fun `the gap is the longest time between two ticks`() {
    val gaps = Gaps()
    for (ms in longArrayOf(1000, 1008, 1060, 1068)) gaps.tick(ms * 1_000_000)
    assertEquals(52f, gaps.worst, .001f)
    assertEquals(4, gaps.ticks)
  }

  @Test
  fun `one tick is no gap`() = assertEquals(0f, Gaps().apply { tick(5) }.worst)

  @Test
  fun `one long stall is one stall, with its length and the stack it was first seen with`() {
    val stalls = StallTracker(120)
    stalls.observe(60) { "never" }
    stalls.observe(130) { "first" }
    stalls.observe(900) { "second" }
    stalls.observe(200) { "third" }
    stalls.observe(0) { "never" }
    stalls.observe(125) { "other" }
    assertEquals(listOf(Stall(900, "first"), Stall(125, "other")), stalls.take())
    assertTrue(stalls.take().isEmpty())
  }

  @Test
  fun `a stall still going when the scene ends is counted once, in that scene`() {
    val stalls = StallTracker(120)
    stalls.observe(200) { "a" }
    assertEquals(1, stalls.take().size)
    stalls.observe(300) { "b" }
    assertTrue("the same stall", stalls.take().isEmpty())
    stalls.observe(0) { "" }
    stalls.observe(200) { "c" }
    assertEquals(1, stalls.take().size)
  }
}
