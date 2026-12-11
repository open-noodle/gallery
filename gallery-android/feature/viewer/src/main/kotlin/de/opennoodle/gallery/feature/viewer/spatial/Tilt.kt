package de.opennoodle.gallery.feature.viewer.spatial

import kotlin.math.atan2
import kotlin.math.sqrt

/** Degrees of tilt that reach the edge of the movement (the web's `TILT_RANGE`). */
const val TILT_RANGE = 20f

/** How much of each reading is taken: the accelerometer jitters in a hand, and the gyroscope would drift instead. */
private const val SMOOTHING = .2f

/**
 * Accelerometer readings (m/s², gravity included) as the scene's target, -1 to 1 on each axis, from how the phone was held when the
 * scene opened. Gravity alone gives the tilt without drift and asks for no permission. Allocates nothing.
 */
class TiltTracker {
  private var rested = false
  private var baseRoll = 0f
  private var basePitch = 0f
  private var roll = 0f
  private var pitch = 0f

  /** Left and right, -1 to 1. */
  var x = 0f
    private set

  /** Away and toward, -1 to 1. */
  var y = 0f
    private set

  /** One reading; the first is the rest. */
  fun update(ax: Float, ay: Float, az: Float) {
    val r = rollOf(ax, ay, az)
    val p = pitchOf(ay, az)
    if (!rested) {
      rested = true
      baseRoll = r
      basePitch = p
      roll = r
      pitch = p
    }
    roll += (r - roll) * SMOOTHING
    pitch += (p - pitch) * SMOOTHING
    x = ((roll - baseRoll) / TILT_RANGE).coerceIn(-1f, 1f)
    y = ((pitch - basePitch) / TILT_RANGE).coerceIn(-1f, 1f)
  }

  /** The next reading is the rest again. */
  fun reset() {
    rested = false
  }

  companion object {
    /** Left or right: positive when the right edge dips. */
    fun rollOf(x: Float, y: Float, z: Float) = Math.toDegrees(atan2(x.toDouble(), sqrt((y * y + z * z).toDouble()))).toFloat()

    /** Forward or back: positive when the top tips away. */
    fun pitchOf(y: Float, z: Float) = Math.toDegrees(atan2(z.toDouble(), y.toDouble())).toFloat()
  }
}
