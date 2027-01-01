package de.opennoodle.gallery.core.rest.editor

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The light on the subject of a portrait; [wire] is its name on the server. */
enum class PortraitLight(val wire: String) {
  Natural("natural"), Studio("studio"), Contour("contour"), Stage("stage"), StageMono("stageMono"), HighKey("highKey");

  companion object {
    /** Null for a light of a newer server. */
    fun of(wire: String?): PortraitLight? = entries.firstOrNull { it.wire == wire }
  }
}

/** Blur and light by how near things are: the Portrait tool (`specs/2026-12-24-portrait-design.md`). Part of [Adjust]. */
@Serializable
data class Portrait(
  /** How much is blurred by its distance from the focus, 0 to 100. */
  val blur: Double = 0.0,
  /** Darkens (-100) or lightens (100) what is behind the focus. */
  val backdrop: Double = 0.0,
  /** The depth that stays sharp, 0 (far) to 100 (near). */
  val focus: Double = 0.0,
  val light: PortraitLight = PortraitLight.Natural,
  val lightStrength: Double = 0.0,
  /** Where the lit face is on the photo as it was taken, and how tall, in parts of its sides. */
  val lightX: Double = 0.5,
  val lightY: Double = 0.5,
  val lightSize: Double = 0.25,
) {
  init {
    require(blur in PERCENT && backdrop in EITHER_WAY && focus in PERCENT && lightStrength in PERCENT)
    require(lightX in PART && lightY in PART && lightSize in PART)
  }

  /** A focus or a place without a blur or a light changes nothing. */
  val isActive: Boolean get() = blur != 0.0 || backdrop != 0.0 || hasLight
  val hasLight: Boolean get() = light != PortraitLight.Natural && lightStrength > 0

  /** This portrait of that subject. */
  fun aimed(aim: PortraitAim) = copy(focus = aim.focus, lightX = aim.lightX, lightY = aim.lightY, lightSize = aim.lightSize)

  /** In that light: as strong as the one before, or in full where there was none. */
  fun lit(by: PortraitLight) =
    copy(light = by, lightStrength = if (by == PortraitLight.Natural) 0.0 else if (lightStrength == 0.0) 100.0 else lightStrength)

  companion object {
    val PERCENT = 0.0..100.0
    val EITHER_WAY = -100.0..100.0
    val PART = 0.0..1.0
    val None = Portrait()

    /** What a first tap on the photo blurs with: enough to see, and short of the most. */
    const val FIRST_BLUR = 50.0

    /** A blur as the opening of a lens, which is how cameras and phones name it. */
    fun aperture(blur: Double): String {
      val tenths = webRound(160 * (1.4 / 16).pow(blur / 100)).toInt()
      return "ƒ/${tenths / 10}.${tenths % 10}"
    }
  }
}

/** A grey picture of the photo as it was taken, whatever its edits; 255 is nearest. */
class DepthMap(private val values: ByteArray, val width: Int, val height: Int) {
  init {
    require(width > 0 && height > 0 && values.size == width * height)
  }

  internal fun at(place: Int): Int = values[place].toInt() and 0xff

  internal fun sample(x: Double, y: Double): Double {
    val left = x.coerceIn(0.0, (width - 1).toDouble())
    val top = y.coerceIn(0.0, (height - 1).toDouble())
    val x0 = left.toInt()
    val y0 = top.toInt()
    val x1 = min(x0 + 1, width - 1)
    val y1 = min(y0 + 1, height - 1)
    fun near(x: Int, y: Int) = at(y * width + x).toDouble()
    return mix(mix(near(x0, y0), near(x1, y0), left - x0), mix(near(x0, y1), near(x1, y1), left - x0), top - y0)
  }

  /** How near a place in the photo is, 0 to 100, in the middle of a few values so that one odd pixel does not decide. */
  fun near(x: Double, y: Double): Double {
    val around = DoubleArray(9) { i -> sample((x + (i % 3 - 1) * 0.008) * width - 0.5, (y + (i / 3 - 1) * 0.008) * height - 0.5) }
    around.sort()
    return webRound(around[4] / 255 * 100)
  }

  companion object {
    /** Of a decoded grey picture, whose colours are all the same. */
    fun ofPixels(pixels: IntArray, width: Int, height: Int) = DepthMap(ByteArray(pixels.size) { (pixels[it] ushr 8).toByte() }, width, height)
  }
}

/** What a portrait is of: what stays sharp and is lit. */
data class PortraitAim(val focus: Double, val lightX: Double, val lightY: Double, val lightSize: Double) {
  companion object {
    /**
     * Until someone taps: the largest of [faces], or else what stands out around the middle, with the light on its upper part. The
     * lower part of a photo does not count for that: the ground in front is always nearest.
     */
    fun of(depth: DepthMap, faces: List<CropBox> = emptyList()): PortraitAim {
      val face = faces.filter { it.height > 0 }.maxByOrNull { it.height }
      if (face != null) {
        val x = ((face.left + face.right) / 2).coerceIn(0.0, 1.0)
        val y = ((face.top + face.bottom) / 2).coerceIn(0.0, 1.0)
        return PortraitAim(depth.near(x, y), x, y, face.height.coerceIn(0.0, 1.0))
      }
      val width = depth.width
      val height = depth.height
      val middle = ArrayList<Int>()
      var y = (height * 0.15).toInt()
      while (y < height * 0.65) {
        var x = (width * 0.25).toInt()
        while (x < width * 0.75) middle += y * width + x++
        y++
      }
      val nearest = middle.map(depth::at).sorted()[(middle.size * 0.75).toInt()]
      val subject = middle.filter { abs(depth.at(it) - nearest) < 30 }
      // The places go row by row, so their rows are in order.
      fun row(share: Double) = (subject[((subject.size - 1) * share).toInt()] / width).toDouble()
      return PortraitAim(
        focus = webRound(nearest / 255.0 * 100),
        lightX = ((subject.sumOf { (it % width).toLong() }.toDouble() / subject.size + 0.5) / width).coerceIn(0.0, 1.0),
        lightY = ((row(0.2) + 0.5) / height).coerceIn(0.0, 1.0),
        lightSize = ((row(0.95) - row(0.05)) / height * 0.5).coerceIn(0.18, 0.4),
      )
    }
  }
}

private fun mix(from: Double, to: Double, amount: Double) = from + (to - from) * amount

private fun mix(from: Float, to: Float, amount: Float) = from + (to - from) * amount

private fun clamp(value: Float) = min(max(value, 0f), 1f)

private fun luma(r: Float, g: Float, b: Float) = 0.213f * r + 0.715f * g + 0.072f * b

private fun smoothstep(from: Float, to: Float, value: Float): Float {
  val t = clamp((value - from) / (to - from))
  return t * t * (3 - 2 * t)
}

private fun half(value: Double) = floor(value + 0.5).toInt()

/** Finds a place of a straightened photo in the one before (`place_of` in `native/crates/native_core/src/gallery.rs`). */
internal class StraightenPlace(width: Double, height: Double, degrees: Double) {
  val a: Double
  val b: Double
  val c: Double
  val d: Double
  val e: Double
  val f: Double

  init {
    val angle = degrees * PI / 180
    val zoom = Straighten.zoom(width, height, degrees)
    val cosine = cos(angle) / zoom
    val sine = sin(angle) / zoom
    val across = sine * height / width
    val down = -sine * width / height
    a = cosine
    b = across
    c = 0.5 - (cosine + across) / 2
    d = down
    e = cosine
    f = 0.5 - (down + cosine) / 2
  }

  fun x(x: Double, y: Double) = a * x + b * y + c

  fun y(x: Double, y: Double) = d * x + e * y + f
}

/** The place in the photo as it was taken of a place in the straightened one, both in parts of its size. */
fun Straighten.undo(x: Double, y: Double, width: Double, height: Double, degrees: Double): Pair<Double, Double> =
  StraightenPlace(width, height, degrees).let { it.x(x, y) to it.y(x, y) }

/**
 * Draws a portrait into ARGB pixels, before the colours: `drawPortrait` of `web/src/lib/gallery/edit/portrait.ts`, which is the
 * arithmetic the server renders the saved photo with (`native/crates/native_core/src/portrait.rs`). The shared fixture
 * `portrait/portrait.json` holds all of them to the same pictures. The blur follows the lens blur of RapidRAW
 * (https://github.com/CyberTimon/RapidRAW, AGPL-3.0).
 *
 * This part stays the same while the sliders move: a photo straightened by [degrees] at the size depth is worked out at, and its
 * refined depth. Off the main thread.
 */
class PortraitWork(pixels: IntArray, private val fromWidth: Int, private val fromHeight: Int, depth: DepthMap, degrees: Double) {
  val width: Int
  val height: Int
  internal val planes: Array<FloatArray>

  /** 0 far to 1 near. */
  val near: FloatArray
  internal val place = StraightenPlace(fromWidth.toDouble(), fromHeight.toDouble(), degrees)
  private val longEdge: Double

  init {
    val scale = min(EDGE / max(fromWidth, fromHeight), 1.0)
    width = max(half(fromWidth * scale), 1)
    height = max(half(fromHeight * scale), 1)
    planes = Array(3) { FloatArray(width * height) }
    val columns = IntArray(width) { it * fromWidth / width }
    val columnEnds = IntArray(width) { max((it + 1) * fromWidth / width, columns[it] + 1) }
    for (y in 0 until height) {
      val top = y * fromHeight / height
      val bottom = max((y + 1) * fromHeight / height, top + 1)
      for (x in 0 until width) {
        var r = 0
        var g = 0
        var b = 0
        for (row in top until bottom) {
          for (i in row * fromWidth + columns[x] until row * fromWidth + columnEnds[x]) {
            val p = pixels[i]
            r += p ushr 16 and 0xff
            g += p ushr 8 and 0xff
            b += p and 0xff
          }
        }
        val count = ((bottom - top) * (columnEnds[x] - columns[x]) * 255).toFloat()
        val i = y * width + x
        planes[0][i] = r / count
        planes[1][i] = g / count
        planes[2][i] = b / count
      }
    }
    longEdge = max(fromWidth, fromHeight) / (hypot(place.a * fromWidth, place.d * fromHeight) / width)
    val guide = FloatArray(width * height) { luma(planes[0][it], planes[1][it], planes[2][it]) }
    val far = FloatArray(width * height) {
      val x = (it % width + 0.5) / width
      val y = (it / width + 0.5) / height
      (depth.sample(place.x(x, y) * depth.width - 0.5, place.y(x, y) * depth.height - 0.5) / 255).toFloat()
    }
    near = refine(far, guide, max(half(longEdge / 60), 2))
  }

  /** The means of a square around each value. */
  private fun means(plane: FloatArray, radius: Int): FloatArray {
    fun pass(from: FloatArray, to: FloatArray, start: Int, step: Int, length: Int) {
      var sum = 0.0
      var count = min(radius, length)
      for (i in 0 until count) sum += from[start + i * step]
      for (i in 0 until length) {
        if (i + radius < length) {
          sum += from[start + (i + radius) * step]
          count++
        }
        if (i > radius) {
          sum -= from[start + (i - radius - 1) * step]
          count--
        }
        to[start + i * step] = (sum / count).toFloat()
      }
    }
    val across = FloatArray(plane.size)
    val both = FloatArray(plane.size)
    for (y in 0 until height) pass(plane, across, y * width, 1, width)
    for (x in 0 until width) pass(across, both, x, width, height)
    return both
  }

  /** A guided filter: the depth map's edges move to the photo's. */
  private fun refine(depth: FloatArray, guide: FloatArray, radius: Int): FloatArray {
    fun each(value: (Int) -> Float) = FloatArray(depth.size, value)
    val guides = means(guide, radius)
    val depths = means(depth, radius)
    val squares = means(each { guide[it] * guide[it] }, radius)
    val both = means(each { depth[it] * guide[it] }, radius)
    val slope = each { (both[it] - guides[it] * depths[it]) / (squares[it] - guides[it] * guides[it] + 0.0012f) }
    val offset = each { depths[it] - slope[it] * guides[it] }
    val slopes = means(slope, radius)
    val offsets = means(offset, radius)
    return each { clamp(slopes[it] * guide[it] + offsets[it]) }
  }

  /** The sums of a disc around each value, a row of the disc at a time. */
  private fun discs(plane: FloatArray, radius: Int): FloatArray {
    val step = width + 1
    val running = DoubleArray(step * height)
    for (y in 0 until height) {
      var sum = 0.0
      for (x in 0 until width) {
        sum += plane[y * width + x]
        running[y * step + x + 1] = sum
      }
    }
    val sums = DoubleArray(plane.size)
    for (y in 0 until height) {
      for (row in max(y - radius, 0) until min(y + radius + 1, height)) {
        val tall = radius + 0.5
        val off = (row - y).toDouble()
        val wide = sqrt(tall * tall - off * off).toInt()
        for (x in 0 until width) sums[y * width + x] += running[row * step + min(x + wide + 1, width)] - running[row * step + max(x - wide, 0)]
      }
    }
    return FloatArray(sums.size) { sums[it].toFloat() }
  }

  /** The blurs of one focus and strength: moving the light does not draw them again. */
  class Blurs internal constructor(internal val away: FloatArray, internal val levels: List<Array<FloatArray>>)

  /** On the caller's dispatcher, each strength of blur in a coroutine of its own. */
  suspend fun blurs(blur: Double, focus: Double): Blurs = coroutineScope {
    val at = (focus / 100).toFloat()
    val away = FloatArray(near.size) { smoothstep(0.08f, 0.4f, abs(near[it] - at)) }
    val glow = FloatArray(near.size) {
      val bright = luma(planes[0][it], planes[1][it], planes[2][it])
      1 + 3 * bright * bright * bright * bright * bright
    }
    val levels = LEVELS.map { level ->
      async {
        val radius = max(half(REACH * longEdge * (blur / 100) * level), 1)
        val weights = FloatArray(away.size) { (smoothstep(0f, level, away[it]) + 0.001f) * glow[it] }
        val total = discs(weights, radius)
        Array(3) { band ->
          val plane = planes[band]
          val light = discs(FloatArray(plane.size) { plane[it] * plane[it] * weights[it] }, radius)
          FloatArray(light.size) { sqrt(light[it] / total[it]) }
        }
      }
    }
    Blurs(away, levels.awaitAll())
  }

  /**
   * Draws [portrait] on the pixels this was made from, or on some of their [rows]: rows share nothing, so parts may be drawn at the
   * same time. [blurs] are those of the portrait's blur and focus, and only needed when it has a blur. Alpha stays.
   */
  fun paint(portrait: Portrait, blurs: Blurs?, pixels: IntArray, into: IntArray, rows: IntRange = 0 until fromHeight) {
    val blurred = blurs.takeIf { portrait.blur > 0 }
    val focus = (portrait.focus / 100).toFloat()
    val behind = (portrait.backdrop / 100 * 2.4).toFloat()
    val face = fromHeight * max(portrait.lightSize, 0.02)
    val lamp = if (portrait.hasLight) Lamp(portrait.light, (portrait.lightStrength / 100).toFloat()) else null
    val columns = Between(fromWidth, width)
    val lines = Between(fromHeight, height)
    val rgb = FloatArray(3)
    for (row in rows) {
      val top = lines.first[row] * width
      val bottom = lines.second[row] * width
      val down = lines.part[row]
      for (column in 0 until fromWidth) {
        val left = columns.first[column]
        val right = columns.second[column]
        val across = columns.part[column]
        val a = (1 - across) * (1 - down)
        val b = across * (1 - down)
        val c = (1 - across) * down
        val d = across * down
        fun from(plane: FloatArray) = plane[top + left] * a + plane[top + right] * b + plane[bottom + left] * c + plane[bottom + right] * d
        val i = row * fromWidth + column
        val p = pixels[i]
        rgb[0] = (p ushr 16 and 0xff) / 255f
        rgb[1] = (p ushr 8 and 0xff) / 255f
        rgb[2] = (p and 0xff) / 255f
        if (blurred != null) {
          val far = from(blurred.away)
          var start = 0f
          var index = 0
          while (index < LEVELS.size && far > start) {
            val level = blurred.levels[index]
            val amount = min((far - start) / (LEVELS[index] - start), 1f)
            for (band in 0..2) rgb[band] = mix(rgb[band], from(level[band]), amount)
            start = LEVELS[index++]
          }
        }
        if (behind != 0f || lamp != null) {
          val near = from(near)
          if (behind != 0f) {
            val gain = exp2(behind * smoothstep(0.04f, 0.24f, focus - near))
            for (band in 0..2) rgb[band] *= gain
          }
          if (lamp != null) {
            val x = (column + 0.5) / fromWidth
            val y = (row + 0.5) / fromHeight
            lamp.shine(
              rgb, smoothstep(0.48f, 0.7f, near / max(focus, 0.05f)),
              ((place.x(x, y) - portrait.lightX) * fromWidth / face).toFloat(), ((place.y(x, y) - portrait.lightY) * fromHeight / face).toFloat(),
            )
          }
        }
        into[i] = (p and ALPHA) or (code(rgb[0]) shl 16) or (code(rgb[1]) shl 8) or code(rgb[2])
      }
    }
  }

  /** Where each of [count] pixels lies among [size] smaller ones: the one before, the one after and how far between. */
  private class Between(count: Int, size: Int) {
    val first = IntArray(count)
    val second = IntArray(count)
    val part = FloatArray(count)

    init {
      for (i in 0 until count) {
        val at = ((i + 0.5) * size / count - 0.5).coerceIn(0.0, (size - 1).toDouble())
        first[i] = at.toInt()
        second[i] = min(first[i] + 1, size - 1)
        part[i] = (at - first[i]).toFloat()
      }
    }
  }

  private class Lamp(private val light: PortraitLight, private val strength: Float) {
    /** [subject] is 1 on the person and 0 behind; [dx], [dy] lead away from the face, in faces. */
    fun shine(rgb: FloatArray, subject: Float, dx: Float, dy: Float) {
      val far = dx * dx + dy * dy
      // What is bright already is lit less: a white shirt keeps its folds.
      val room = 1 - clamp(luma(rgb[0], rgb[1], rgb[2]))
      fun spare(gain: Float) = if (gain > 1) 1 + (gain - 1) * min(1.5f * room, 1f) else gain
      when (light) {
        PortraitLight.Natural -> Unit
        PortraitLight.Studio -> {
          val on = exp(-far * 0.16f)
          val gain = spare(exp2(0.75f * on))
          for (band in 0..2) {
            val value = rgb[band] * gain
            val bright = mix(value, 1 - (1 - clamp(value)).pow(1.35f), 0.8f * on)
            rgb[band] = mix(rgb[band], bright, strength * subject) * (1 - 0.14f * strength * (1 - subject))
          }
        }
        PortraitLight.Contour -> {
          // From one side of the face to the other, and less of it further away.
          val side = (dx - 0.2f) * 1.1f
          val shade = 0.5f + 0.5f * side / sqrt(1 + side * side)
          val gain = spare(mix(0.75f, mix(1.4f, 0.34f, shade), exp(-far * 0.03f)))
          for (band in 0..2) {
            val shaped = (rgb[band] * gain - 0.5f) * 1.14f + 0.5f
            rgb[band] = mix(rgb[band], shaped, strength * subject) * (1 - 0.35f * strength * (1 - subject))
          }
        }
        PortraitLight.Stage, PortraitLight.StageMono, PortraitLight.HighKey -> {
          val isHigh = light == PortraitLight.HighKey
          val gain = if (isHigh) exp2(0.5f * exp(-far * 0.16f) + 0.12f) else spare(mix(0.5f, 1.5f, exp(-far * 0.05f)))
          val grey = luma(clamp(rgb[0] * gain), clamp(rgb[1] * gain), clamp(rgb[2] * gain))
          val mono = if (isHigh) 1 - (1 - grey).pow(1.3f) else (grey - 0.5f) * 1.25f + 0.5f
          val backdrop = if (isHigh) 0.97f else 0.012f
          for (band in 0..2) {
            val person = if (light == PortraitLight.Stage) rgb[band] * gain else mono
            rgb[band] = mix(rgb[band], mix(backdrop, person, subject), strength)
          }
        }
      }
    }
  }

  private companion object {
    const val ALPHA = -0x1000000
    const val EDGE = 640.0
    const val REACH = 0.026
    val LEVELS = floatArrayOf(0.25f, 0.5f, 1f)

    fun exp2(value: Float) = 2f.pow(value)

    fun code(value: Float) = (clamp(value) * 255 + 0.5f).toInt()
  }
}
