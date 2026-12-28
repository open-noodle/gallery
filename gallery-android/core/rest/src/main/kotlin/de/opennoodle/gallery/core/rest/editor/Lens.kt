package de.opennoodle.gallery.core.rest.editor

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A picture on a face: its middle and width in the distance between the eyes, x towards the right eye and y down the face from between
 * them, and how far it is turned.
 */
data class LensPart(val art: LensArt, val x: Double, val y: Double, val width: Double, val turn: Double = 0.0)

/** Lies over the whole photo, once, however many faces have the lens. */
data class LensMood(
  /** Darkens and colours everything, like a filter in front of the camera. */
  val tint: String? = null,
  /** Lies over everything, which lifts the darkest parts. */
  val haze: String? = null,
  val hazeOpacity: Double = 0.0,
  val grain: Double = 0.0,
  val hasScratches: Boolean = false,
  /** Evening sun through a blind. */
  val hasBlinds: Boolean = false,
)

/** A part of the photo that is bent: its middle, how far, and how much is shown there across and down the face. */
data class LensPull(val x: Double, val y: Double, val radius: Double, val across: Double, val down: Double)

/** Where something is on a face, and how large. */
data class LensSpot(val x: Double, val y: Double, val size: Double) {
  companion object {
    val all: List<LensSpot> get() = LensList.spots
  }
}

/** What sits on a face (`web/src/lib/gallery/edit/lens.ts`). It is drawn on the untouched photo, so it turns and mirrors with it. */
data class Lens(
  val parts: List<LensPart> = emptyList(),
  /** Scattered over the face, clear of the eyes and the mouth. */
  val spots: LensArt? = null,
  val hasBlush: Boolean = false,
  val mood: LensMood? = null,
  /** Under the face, upright however the head is held. */
  val below: LensArt? = null,
  /** Words instead. */
  val hasText: Boolean = false,
  val bends: List<LensPull> = emptyList(),
) {
  /** It darkens the photo, as a highlighter does. */
  val darkens: Boolean get() = hasBlush || mood?.tint != null

  companion object {
    /** Always the same numbers between 0 and 1, so that a lens looks the same each time it is drawn. */
    fun chance(i: Int, k: Int): Double = (sin(i * 127.1 + k * 311.7) * 43758.5).let { it - floor(it) }
  }
}

/** Its size and shapes, as `LensList` says. */
val LensArt.shapes: String get() = LensList.art.getValue(this)

/** The face under a lens, in the units of the view but on the untouched photo. */
class LensFace(mark: MarkupMark, view: MarkupView) {
  val x: Double
  val y: Double

  /** Between the eyes. */
  val size: Double
  val cosine: Double
  val sine: Double

  init {
    val p = if (mark.points.size >= 4) mark.points else listOf(.5, .5, .5, .5)
    val dx = (p[2] - p[0]) * view.width
    val dy = (p[3] - p[1]) * view.height
    size = max(hypot(dx, dy), 1e-6)
    x = (p[0] + p[2]) / 2 * view.width
    y = (p[1] + p[3]) / 2 * view.height
    cosine = dx / size
    sine = dy / size
  }

  internal fun place(right: Double, down: Double) = MarkupPoint(x + (right * cosine - down * sine) * size, y + (right * sine + down * cosine) * size)

  /** What the selection shows around it, in the frame. */
  internal fun box(view: MarkupView): MarkupBox {
    val p = place(0.0, 0.35)
    val middle = view.toFrame(MarkupPoint(p.x / view.width, p.y / view.height))
    val reach = size * 1.7 * view.zoom
    return MarkupBox(middle.x - reach, middle.y - reach, reach * 2, reach * 2)
  }

  /** [size] is what the size of the thing there is counted in; [angle] is in radians. */
  data class Below(val place: MarkupPoint, val angle: Double, val size: Double)

  /** Under the face as the screen shows it, and always on the photo. */
  fun below(view: MarkupView): Below {
    val middle = view.toFrame(MarkupPoint(x / view.width, y / view.height))
    val angle = -view.rotation * PI / 180
    val reach = size * view.zoom * 3
    fun within(value: Double, end: Double) = value.coerceIn(end * 0.14, end * 0.86)
    return Below(
      MarkupPoint(within(middle.x - sin(angle) * reach, view.width), within(middle.y + cos(angle) * reach, view.height)),
      angle, min(view.width, view.height) * view.zoom,
    )
  }
}

/** A circle of the photo that a lens bends (`MarkupLensBendDto`). */
data class LensBend(
  /** Parts of the untouched photo: the middle, and the place on the edge towards the right eye. */
  val points: List<Double>,
  /** How much of what is there is shown in the middle, across the face and down it: 1 changes nothing, less makes it larger. */
  val across: Double,
  val down: Double,
) : PhotoPatch {
  private class Circle(val middle: MarkupPoint, val edge: MarkupPoint) {
    val radius = middle.distance(edge)
    val cosine get() = (edge.x - middle.x) / radius
    val sine get() = (edge.y - middle.y) / radius
  }

  private fun circle(view: MarkupView) = Circle(view.toFrame(MarkupPoint(points[0], points[1])), view.toFrame(MarkupPoint(points[2], points[3])))

  override fun part(view: MarkupView): PhotoPart? = circle(view).takeIf { it.radius >= 1 }?.let { PhotoPart.around(it.middle, it.radius, view) }

  /** `bend` in `native/crates/native_core/src/bend.rs`, which draws the saved photo, and `web/src/lib/gallery/edit/bend.ts`. */
  override fun made(from: IntArray, part: PhotoPart, view: MarkupView): IntArray {
    val made = from.copyOf()
    val circle = circle(view)
    val middle = circle.middle
    val cosine = circle.cosine
    val sine = circle.sine
    for (row in 0 until part.height) for (column in 0 until part.width) {
      val dx = part.left + column + 0.5 - middle.x
      val dy = part.top + row + 0.5 - middle.y
      val away = sqrt(dx * dx + dy * dy) / circle.radius
      if (away >= 1) continue
      val fade = away * away * (3 - 2 * away)
      val along = (dx * cosine + dy * sine) * (across + (1 - across) * fade)
      val beside = (dy * cosine - dx * sine) * (down + (1 - down) * fade)
      made[row * part.width + column] = part.between(from, middle.x + along * cosine - beside * sine, middle.y + along * sine + beside * cosine)
    }
    return made
  }

  companion object {
    /** Of one mark on a photo of the view's shape. */
    fun of(mark: MarkupMark, view: MarkupView): List<LensBend> {
      val pulls = mark.lens?.lens?.bends.orEmpty()
      if (pulls.isEmpty()) return emptyList()
      val face = LensFace(mark, view)
      val strength = mark.opacity / 100
      return pulls.map { pull ->
        val middle = face.place(pull.x, pull.y)
        val edge = face.place(pull.x + pull.radius, pull.y)
        LensBend(
          listOf(middle.x / view.width, middle.y / view.height, edge.x / view.width, edge.y / view.height).map(MarkupView::round),
          1 + (pull.across - 1) * strength, 1 + (pull.down - 1) * strength,
        )
      }
    }
  }
}

/** Something that shows a part of the photo in another way, worked out from its pixels. */
interface PhotoPatch {
  /** What it covers of a photo as large as [view], and a pixel around it; null beside the photo. */
  fun part(view: MarkupView): PhotoPart?

  /** The ARGB pixels of [part] as it shows them. */
  fun made(from: IntArray, part: PhotoPart, view: MarkupView): IntArray

  companion object {
    /** Of what is drawn on a photo of this shape, in the server's order: magnifiers show what the lenses bent. */
    fun of(marks: List<MarkupMark>, width: Double, height: Double): List<PhotoPatch> {
      val view = MarkupView(width, height)
      return marks.flatMap { LensBend.of(it, view) } + marks.mapNotNull { Loupe.of(it, width, height) }
    }

    /** Draws them on ARGB [pixels], straightened and coloured, in place. */
    fun draw(pixels: IntArray, width: Int, height: Int, patches: List<PhotoPatch>, degrees: Double) {
      val view = MarkupView(width.toDouble(), height.toDouble(), degrees)
      for (patch in patches) {
        val part = patch.part(view) ?: continue
        val from = IntArray(part.width * part.height)
        for (row in 0 until part.height) {
          val start = (part.top + row) * width + part.left
          pixels.copyInto(from, row * part.width, start, start + part.width)
        }
        val made = patch.made(from, part, view)
        for (row in 0 until part.height) made.copyInto(pixels, (part.top + row) * width + part.left, row * part.width, (row + 1) * part.width)
      }
    }
  }
}

/** Pixels of a photo: [width] by [height] of them, from ([left], [top]) on. */
data class PhotoPart(val left: Int, val top: Int, val width: Int, val height: Int) {
  /** The ARGB pixel at a place of the photo, mixed from the four around it. What is outside of the part is as its edge. */
  internal fun between(from: IntArray, x: Double, y: Double): Int {
    fun at(x: Int, y: Int) = from[(y - top).coerceIn(0, height - 1) * width + (x - left).coerceIn(0, width - 1)]
    val west = floor(x - 0.5).toInt()
    val north = floor(y - 0.5).toInt()
    val east = x - 0.5 - west
    val down = y - 0.5 - north
    val nw = at(west, north)
    val ne = at(west + 1, north)
    val sw = at(west, north + 1)
    val se = at(west + 1, north + 1)
    fun band(shift: Int): Int {
      fun part(p: Int) = (p ushr shift and 255).toDouble()
      val upper = part(nw) * (1 - east) + part(ne) * east
      val lower = part(sw) * (1 - east) + part(se) * east
      return (upper * (1 - down) + lower * down + 0.5).toInt() shl shift
    }
    return (255 shl 24) or band(16) or band(8) or band(0)
  }

  internal companion object {
    fun around(middle: MarkupPoint, reach: Double, view: MarkupView): PhotoPart? {
      fun side(value: Double, end: Double) = value.coerceIn(0.0, end).toInt()
      val left = side(floor(middle.x - reach) - 1, view.width)
      val top = side(floor(middle.y - reach) - 1, view.height)
      val right = side(ceil(middle.x + reach) + 1, view.width)
      val bottom = side(ceil(middle.y + reach) + 1, view.height)
      return PhotoPart(left, top, right - left, bottom - top).takeIf { it.width > 0 && it.height > 0 }
    }
  }
}
