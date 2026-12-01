package de.opennoodle.gallery.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSpringTest {
  private fun run(spring: FrameSpring, seconds: Float, frame: Float = 1 / 120f): Float {
    var left = seconds
    while (left > 0) {
      spring.step(frame)
      left -= frame
    }
    return spring.value
  }

  @Test
  fun `it ends at its target and says so`() {
    for (token in Spring.entries) {
      val spring = FrameSpring(token, 0f)
      spring.target = 1f
      run(spring, 3f)
      assertEquals(token.name, 1f, spring.value, 0f)
      assertFalse(token.name, spring.isMoving)
      assertFalse(spring.step(.016f))
    }
  }

  @Test
  fun `the frame rate does not change where it is`() {
    for (token in listOf(Spring.Density, Spring.Gentle, Spring.Flight, Spring.Fade)) {
      val slow = FrameSpring(token).apply { target = 100f }
      val fast = FrameSpring(token).apply { target = 100f }
      assertEquals(token.name, run(slow, .2f, 1 / 60f), run(fast, .2f, 1 / 120f), 2.5f)
    }
  }

  @Test
  fun `sent elsewhere it keeps its place and its speed`() {
    val spring = FrameSpring(Spring.Density).apply { target = 1f }
    run(spring, .08f)
    val value = spring.value
    val speed = spring.speed
    spring.target = -1f
    assertEquals(value, spring.value, 0f)
    assertEquals(speed, spring.speed, 0f)
    spring.step(.004f)
    assertTrue("it turned at once", spring.value > value)
  }

  @Test
  fun `after a pause it goes on instead of jumping`() {
    val spring = FrameSpring(Spring.Density).apply { target = 1f }
    spring.step(10f)
    assertTrue(spring.value < .95f)
  }

  @Test
  fun `reduced, it is there`() {
    val spring = FrameSpring(Spring.Density).apply { target = 1f }
    assertTrue(spring.step(.001f, reduced = true))
    assertEquals(1f, spring.value, 0f)
    assertFalse(spring.isMoving)
  }

  @Test
  fun `the same spring in one formula`() {
    for (token in Spring.entries) {
      val spring = FrameSpring(token).apply { target = 1f }
      for (k in 1..30) {
        spring.step(1 / 60f)
        assertEquals("${token.name} at $k", spring.value, token.progress(k / 60f), .05f)
      }
      assertEquals(0f, token.progress(0f), 0f)
      assertEquals(1f, token.progress(5f), 0f)
    }
  }
}
