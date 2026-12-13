package de.opennoodle.gallery.feature.viewer.spatial

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// Spatial Scene (specs/2026-10-29-spatial-scene-design.md): the depth map's maths of the web viewer (`depth.ts`) and of Flutter
// (`depth.dart`), one to one, so that the three draw the same scene. A depth is a byte, 255 the nearest.

/** The red of each pixel (ARGB): the map is grey. */
fun depthOfPixels(pixels: IntArray): ByteArray = ByteArray(pixels.size) { (pixels[it] ushr 16).toByte() }

/**
 * The plane that stays still: the mean depth of the foreground, split from the background by Otsu's threshold, as the server
 * computes it. The subject stays and the background moves behind it, which puts the stretching at its edges into the background,
 * where it shows least. 0 to 1.
 */
fun subjectDepth(depth: ByteArray): Float {
  val histogram = DoubleArray(256)
  for (value in depth) histogram[value.toInt() and 0xFF]++
  val total = depth.size.toDouble()
  var sum = 0.0
  for (i in 0 until 256) sum += i * histogram[i]
  var best = 0.0
  var threshold = 127
  var backgroundCount = 0.0
  var backgroundSum = 0.0
  for (i in 0 until 256) {
    backgroundCount += histogram[i]
    backgroundSum += i * histogram[i]
    val foregroundCount = total - backgroundCount
    if (backgroundCount == 0.0 || foregroundCount == 0.0) continue
    val gap = backgroundSum / backgroundCount - (sum - backgroundSum) / foregroundCount
    val between = backgroundCount * foregroundCount * gap * gap
    if (between <= best) continue
    best = between
    threshold = i
  }
  var count = 0.0
  var foreground = 0.0
  for (i in threshold + 1 until 256) {
    count += histogram[i]
    foreground += i * histogram[i]
  }
  return (if (count > 0) foreground / count / 255 else sum / total / 255).toFloat()
}

/**
 * A max filter in two passes: near (bright) edges grow outwards by [radius] pixels, so that the shader never takes a sliver of the
 * subject for background and smears it across.
 */
fun dilate(depth: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
  if (radius <= 0) return depth
  val rows = ByteArray(depth.size)
  val out = ByteArray(depth.size)
  for (y in 0 until height) {
    val row = y * width
    for (x in 0 until width) {
      var most = 0
      for (k in max(0, x - radius)..min(width - 1, x + radius)) most = max(most, depth[row + k].toInt() and 0xFF)
      rows[row + x] = most.toByte()
    }
  }
  for (y in 0 until height) {
    for (x in 0 until width) {
      var most = 0
      for (k in max(0, y - radius)..min(height - 1, y + radius)) most = max(most, rows[k * width + x].toInt() and 0xFF)
      out[y * width + x] = most.toByte()
    }
  }
  return out
}

/** A grey map as opaque pixels (ARGB), for a bitmap the shader reads. */
fun pixelsOfDepth(depth: ByteArray): IntArray = IntArray(depth.size) {
  val v = depth[it].toInt() and 0xFF
  (0xFF shl 24) or (v shl 16) or (v shl 8) or v
}

/**
 * A damped spring stepped by [step]'s seconds, so that the scene eases after the tilt instead of jumping there; a little
 * underdamped, which reads as a thing. Not `ui:motion`'s: it follows a target that moves every frame, as the other two viewers do.
 */
class SceneSpring {
  var position = 0f
  var velocity = 0f

  fun step(target: Float, dt: Float, stiffness: Float = 60f, dampingRatio: Float = .9f) {
    val damping = 2 * sqrt(stiffness) * dampingRatio
    velocity += ((target - position) * stiffness - velocity * damping) * dt
    position += velocity * dt
  }

  fun snap(target: Float) {
    position = target
    velocity = 0f
  }
}
