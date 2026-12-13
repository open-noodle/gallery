package de.opennoodle.gallery.bench.host

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeCoreTest {
  @Test
  fun `the library is the same every time, newest first`() {
    val days = sampleDays(5_000)
    assertArrayEquals(days, sampleDays(5_000))
    assertTrue(days.asList().zipWithNext().all { (a, b) -> a >= b })
  }
}
