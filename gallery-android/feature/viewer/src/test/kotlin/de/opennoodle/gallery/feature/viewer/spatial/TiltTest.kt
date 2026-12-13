package de.opennoodle.gallery.feature.viewer.spatial

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** `mobile/test/gallery/spatial/tilt_test.dart`. */
class TiltTest {
  private val g = 9.81f

  /** Gravity as the accelerometer reads it for a phone held upright, leaned [roll] degrees to the right and its top tipped [pitch] away. */
  private fun reading(roll: Float = 0f, pitch: Float = 0f): FloatArray {
    val r = Math.toRadians(roll.toDouble())
    val p = Math.toRadians(pitch.toDouble())
    return floatArrayOf((g * sin(r)).toFloat(), (g * cos(r) * cos(p)).toFloat(), (g * cos(r) * sin(p)).toFloat())
  }

  private fun TiltTracker.settle(value: FloatArray): Pair<Float, Float> {
    repeat(100) { update(value[0], value[1], value[2]) }
    return x to y
  }

  @Test
  fun `roll and pitch are read off gravity`() {
    val (x, y, z) = reading(roll = 10f, pitch = 15f).toList()
    assertEquals(10f, TiltTracker.rollOf(x, y, z), 1e-4f)
    assertEquals(15f, TiltTracker.pitchOf(y, z), 1e-4f)
  }

  @Test
  fun `it starts at rest however the phone is held`() {
    val tracker = TiltTracker()
    val (x, y, z) = reading(roll = 5f, pitch = 40f).toList()
    tracker.update(x, y, z)
    assertEquals(0f to 0f, tracker.x to tracker.y)
  }

  @Test
  fun `the tilt range reaches the edge of the movement, from where it rested`() {
    val tracker = TiltTracker()
    reading(pitch = 30f).let { tracker.update(it[0], it[1], it[2]) }
    val half = tracker.settle(reading(roll = TILT_RANGE / 2, pitch = 30f))
    assertEquals(.5f, half.first, 1e-3f)
    assertEquals(0f, half.second, 1e-3f)
    val away = tracker.settle(reading(pitch = 30f + TILT_RANGE))
    assertEquals(0f, away.first, 1e-3f)
    assertEquals(1f, away.second, 1e-3f)
  }

  @Test
  fun `past the range it stays at the edge`() {
    val tracker = TiltTracker()
    reading().let { tracker.update(it[0], it[1], it[2]) }
    assertEquals(-1f, tracker.settle(reading(roll = -3 * TILT_RANGE)).first, 1e-6f)
  }

  @Test
  fun `after a reset the next reading is the rest`() {
    val tracker = TiltTracker()
    tracker.settle(reading(roll = 15f))
    tracker.reset()
    reading(roll = 15f).let { tracker.update(it[0], it[1], it[2]) }
    assertEquals(0f to 0f, tracker.x to tracker.y)
  }
}
