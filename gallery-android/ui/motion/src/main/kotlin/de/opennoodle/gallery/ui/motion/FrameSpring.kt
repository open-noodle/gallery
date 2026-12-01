package de.opennoodle.gallery.ui.motion

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A spring for what draws itself, stepped once a frame. It keeps its speed when [target] changes, so anything that moves can be
 * caught and sent elsewhere.
 */
class FrameSpring(var spring: Spring, value: Float = 0f) {
  var value = value
  var target = value

  /** Per second. */
  var speed = 0f

  val isMoving: Boolean get() = value != target || speed != 0f

  fun snap(to: Float) {
    value = to
    target = to
    speed = 0f
  }

  /** [reduced]: it is there at once. True when it moved. */
  fun step(seconds: Float, reduced: Boolean = false): Boolean {
    if (!isMoving) return false
    if (reduced) {
      snap(target)
      return true
    }
    // After a pause it goes on from where it was, rather than jump to where it would have been.
    var left = min(seconds, LONGEST)
    val friction = 2 * spring.damping * sqrt(spring.stiffness)
    while (left > 0f) {
      val h = min(left, STEP)
      speed += (-spring.stiffness * (value - target) - friction * speed) * h
      value += speed * h
      left -= h
    }
    if (abs(value - target) < .001f && abs(speed) < .01f) snap(target)
    return true
  }

  private companion object {
    const val STEP = .004f
    const val LONGEST = .064f
  }
}
