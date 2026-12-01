package de.opennoodle.gallery.bench.probe

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread

/** ART's counters are deprecated, so what they count is checked on every Android version we test on. */
@RunWith(AndroidJUnit4::class)
class DrawMeterTest {
  private val meter = DrawMeter()
  private val kept = arrayOfNulls<Any>(64)

  @Test
  fun drawingThatAllocatesNothingCountsZero() {
    meter.draw { kept.fill(null) }
    meter.begin()
    repeat(100) { meter.draw(quiet) }
    val d = meter.end()
    assertEquals(100, d.frames)
    assertEquals(0L, d.objects)
    assertEquals(0, d.worst)
  }

  private val quiet = { kept.fill(null) }

  @Test
  fun eachObjectIsCountedAndTheWorstFrameIsKnown() {
    meter.begin()
    for (n in intArrayOf(3, 7, 0)) meter.draw { repeat(n) { kept[it] = IntArray(100) } }
    val d = meter.end()
    assertTrue("${d.objects}", d.objects in 10..13)
    assertTrue("${d.worst}", d.worst in 7..8)
    assertTrue("${d.bytes}", d.bytes >= 10 * 400)
  }

  @Test
  fun otherThreadsDoNotCount() {
    val noise = Array(4) { thread { repeat(50_000) { kept[it % 64] = IntArray(16) } } }
    meter.begin()
    repeat(100) { meter.draw(quiet) }
    val d = meter.end()
    noise.forEach { it.join() }
    assertEquals(0L, d.objects)
  }

  @Test
  fun nothingIsCountedOutsideAScene() {
    meter.draw { kept[0] = IntArray(1) }
    meter.begin()
    assertEquals(0, meter.end().frames)
  }
}
