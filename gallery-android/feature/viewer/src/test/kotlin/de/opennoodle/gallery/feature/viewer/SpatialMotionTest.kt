package de.opennoodle.gallery.feature.viewer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How the scene moves (`spatial_scene_overlay.widget.dart`, `SpatialSceneViewer.svelte`): it follows the tilt on a spring, sways on
 * its own after 2.5 s without input, which reduced motion leaves out (spec 6.6: movement ends at once), and a finger wins over both.
 */
class SpatialMotionTest {
  private val second = 1_000_000_000L
  private fun state() = SpatialState(FakeExtras(), CoroutineScope(Dispatchers.Unconfined))

  /** Frames at 60 per second from [from] for [seconds]. */
  private fun SpatialState.run(from: Long, seconds: Float, reduced: Boolean = false): Long {
    var now = from
    repeat((seconds * 60).toInt()) {
      now += second / 60
      step(now, reduced)
    }
    return now
  }

  @Test
  fun `it follows the tilt, easing there on its spring`() {
    val s = state()
    var now = s.run(second, .1f)
    s.tilted(.5f, -.2f, now)
    now = s.run(now, .05f)
    assertTrue("on its way, not there", s.x.position in .01f..<.5f)
    s.tilted(.5f, -.2f, now)
    s.run(now, 1f)
    assertEquals(.5f, s.x.position, .02f)
    assertEquals(-.2f, s.y.position, .02f)
  }

  @Test
  fun `left alone it sways on its own after a while`() {
    val s = state()
    var now = s.run(second, .1f)
    s.tilted(.2f, 0f, now)
    now = s.run(now, 2f)
    assertEquals("where it was tilted, before 2.5 s", .2f, s.x.position, .01f)
    // A hand that holds still is no input.
    s.tilted(.2f, 0f, now)
    s.run(now, 3f)
    assertNotEquals(.2f, s.x.position, .05f)
  }

  @Test
  fun `with reduced motion it does not sway, and goes where it is tilted at once`() {
    val s = state()
    var now = s.run(second, 5f, reduced = true)
    assertEquals(0f, s.x.position, 0f)
    assertEquals(0f, s.y.position, 0f)
    s.tilted(.4f, .3f, now)
    now += second / 60
    s.step(now, reduced = true)
    assertEquals(.4f, s.x.position, 0f)
    assertEquals(.3f, s.y.position, 0f)
  }

  @Test
  fun `a finger steers it, and the tilt waits until it lets go`() {
    val s = state()
    var now = s.run(second, .1f)
    s.isSteered = true
    s.steer(-1f, 0f, now)
    s.tilted(1f, 1f, now)
    now = s.run(now, 1.5f)
    assertEquals(-1f, s.x.position, .03f)
    s.isSteered = false
    s.tilted(1f, 1f, now)
    s.run(now, 1.5f)
    assertEquals(1f, s.x.position, .03f)
  }

  @Test
  fun `looking around goes a step further each time, and back to the middle`() {
    val s = state()
    val looks = (1..5).map {
      s.lookAround(second)
      s.run(second, 1.5f, reduced = true)
      s.x.position to s.y.position
    }
    assertEquals(listOf(-1f to 0f, 0f to -1f, 1f to 0f, 0f to 1f, 0f to 0f), looks)
  }
}
