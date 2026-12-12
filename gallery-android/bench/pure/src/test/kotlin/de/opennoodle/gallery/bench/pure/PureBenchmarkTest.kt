package de.opennoodle.gallery.bench.pure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PureBenchmarkTest {
  private var clock = 0L
  private var runs = 0

  /** Every call of the body takes what `cost` says, by the clock. */
  private fun benchmark() = PureBenchmark(nanoTime = { clock }, timed = true)

  private fun spend(ms: Double) {
    runs++
    clock += (ms * 1e6).toLong()
  }

  @Test
  fun `the median, so one slow round does not count`() {
    val bench = benchmark()
    assertEquals(2.0, bench.medianMs { spend(if (runs % 5 == 4) 500.0 else 2.0) }, .001)
  }

  @Test
  fun `rounds before the code is compiled do not count`() {
    assertEquals(1.0, benchmark().medianMs { spend(if (runs < 10) 90.0 else 1.0) }, .001)
  }

  @Test
  fun `slower than the bound fails with both numbers`() {
    val e = assertThrows(AssertionError::class.java) { benchmark().assertWithin("index", 10.0) { spend(11.0) } }
    assertTrue(e.message!!, "index" in e.message!! && "11.0" in e.message!! && "10.0" in e.message!!)
    benchmark().assertWithin("index", 10.0) { spend(10.0) }
  }

  @Test
  fun `a busy machine gets another try`() {
    var tries = 0
    benchmark().assertWithin("index", 10.0) {
      if (runs % PureBenchmark.ROUNDS == 0) tries++
      spend(if (tries <= 1) 50.0 else 5.0)
    }
  }

  @Test
  fun `work that grows with its square is not linear`() {
    benchmark().assertGrowth("index", 1_000, 10_000, atMost = 20.0) { n -> spend(n / 1000.0) }
    val e = assertThrows(AssertionError::class.java) {
      benchmark().assertGrowth("index", 1_000, 10_000, atMost = 20.0) { n -> spend(n / 1000.0 * n / 1000.0) }
    }
    assertTrue(e.message!!, "100" in e.message!!)
  }

  @Test
  fun `work too small to time is refused, not passed`() {
    assertThrows(AssertionError::class.java) { benchmark().assertGrowth("nothing", 1, 10, atMost = 20.0) { spend(.00001) } }
  }

  @Test
  fun `without -Pscale the body runs once and is not timed`() {
    PureBenchmark(nanoTime = { clock }, timed = false).assertWithin("index", 10.0) { spend(11.0) }
    assertEquals(1, runs)
    PureBenchmark(nanoTime = { clock }, timed = false).assertGrowth("index", 1_000, 10_000, atMost = 20.0) { n -> spend(n / 1000.0 * n / 1000.0) }
    assertEquals(3, runs)
  }
}
