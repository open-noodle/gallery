package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** What can be drawn on a photo, with the server's names (`MarkupKind`). */
@Serializable
enum class MarkupKind(val wire: String) {
  @SerialName("pen") Pen("pen"),
  @SerialName("highlighter") Highlighter("highlighter"),
  @SerialName("pencil") Pencil("pencil"),
  @SerialName("line") Line("line"),
  @SerialName("arrow") Arrow("arrow"),
  @SerialName("box") Box("box"),
  @SerialName("oval") Oval("oval"),
  @SerialName("star") Star("star"),
  @SerialName("bubble") Bubble("bubble"),
  @SerialName("text") Text("text"),
  @SerialName("signature") Signature("signature"),
  @SerialName("magnifier") Magnifier("magnifier"),

  /** A sticker someone uploaded. */
  @SerialName("picture") Picture("picture"),

  /** On a face. */
  @SerialName("lens") Lens("lens");

  val isFreehand: Boolean get() = this == Pen || this == Highlighter || this == Pencil

  /** Between two ends, or drawn by hand: every point of it turns with the photo. The others keep their shape. */
  val isLine: Boolean get() = isFreehand || this == Line || this == Arrow

  /** It has a right way up. */
  val isUpright: Boolean get() = this == Text || this == Star || this == Bubble || this == Signature || this == Picture

  /** It has a middle and a size. */
  val isSized: Boolean get() = this == Text || this == Picture
  val canBeFilled: Boolean get() = this == Box || this == Oval || this == Star || this == Bubble || this == Text

  companion object {
    fun of(wire: String?): MarkupKind? = entries.firstOrNull { it.wire == wire }
  }
}

@Serializable
enum class MarkupFont(val wire: String) {
  @SerialName("plain") Plain("plain"),
  @SerialName("round") Round("round"),
  @SerialName("serif") Serif("serif"),
  @SerialName("hand") Hand("hand"),
  @SerialName("typed") Typed("typed");

  companion object {
    fun of(wire: String?): MarkupFont? = entries.firstOrNull { it.wire == wire }
  }
}

/** One line, shape or text on a photo (`MarkupMarkDto`). */
@Serializable
data class MarkupMark(
  val kind: MarkupKind,
  /**
   * Places as parts of the untouched photo: x, y, x, y. All of a line drawn by hand; two ends; two opposite corners; the middle of a
   * text or a sticker; the middle of a magnifier and a place on its edge; the two eyes under a lens, the one on the left first.
   */
  val points: List<Double>,
  /** `#rrggbb`, in lower case. */
  val color: String = MarkupColor.Red.hex,
  /** How thick its lines are, how large a text is, or the longer side of an uploaded sticker, in thousandths of the photo's long edge. */
  val width: Double = 8.0,
  /** 1 to 100. */
  val opacity: Double = 100.0,
  val text: String? = null,
  val font: MarkupFont? = null,
  /** A shape is filled, or a text has a background. */
  val filled: Boolean = false,
  /** The lines of a signature, as parts of its box. */
  val strokes: List<List<Double>>? = null,
  /** The server's id of an uploaded sticker. */
  val picture: String? = null,
  val lens: LensId? = null,
) {
  /** A text without a word is a mark nobody can see. */
  val isSeen: Boolean get() = kind != MarkupKind.Text || !text.isNullOrBlank()

  /** A sticker is a text of one emoji, so nothing that reads marks has to know stickers. */
  val isSticker: Boolean get() = kind == MarkupKind.Text && Emoji.isOne(text.orEmpty())

  /** Its colour cannot be chosen. */
  val hasOwnColors: Boolean get() = isSticker || kind == MarkupKind.Picture || kind == MarkupKind.Lens

  /** It needs the layer that darkens. */
  val darkens: Boolean get() = kind == MarkupKind.Highlighter || lens?.lens?.darkens == true

  companion object {
    /** How large a text or a sticker can be made. */
    val TEXT_SIZES = 15.0..600.0

    /** The server takes this many numbers for one line. */
    private const val MOST_NUMBERS = 4000

    /** Adds a place to a line. One that has all the places it may have keeps every other of them. */
    fun extended(points: List<Double>, by: MarkupPoint): List<Double> {
      val kept = if (points.size + 2 > MOST_NUMBERS) places(points).filterIndexed { i, _ -> i % 2 == 0 }.flatMap { listOf(it.x, it.y) } else points
      return kept + by.x + by.y
    }

    fun places(points: List<Double>): List<MarkupPoint> = List(points.size / 2) { MarkupPoint(points[it * 2], points[it * 2 + 1]) }
  }
}

/** The colours that are offered; any other can be mixed. */
enum class MarkupColor(val hex: String) {
  Red("#e5383b"), Orange("#f77f00"), Yellow("#ffd23f"), Green("#2fa84f"), Blue("#1d7afc"), Purple("#8a4fff"), White("#ffffff"), Black("#111111");

  companion object {
    /** `0xrrggbb` of `#rrggbb`; black for what is none. */
    fun rgb(hex: String): Int = (hex.drop(1).toIntOrNull(16) ?: 0) and 0xffffff

    fun hex(rgb: Int): String = "#" + (rgb and 0xffffff).toString(16).padStart(6, '0')

    /** White writing can be read on it. */
    fun isDark(hex: String): Boolean = rgb(hex).let { (it shr 16) * 0.3 + (it shr 8 and 255) * 0.59 + (it and 255) * 0.11 < 150 }
  }
}

data class MarkupPoint(val x: Double, val y: Double) {
  fun distance(to: MarkupPoint): Double = hypot(x - to.x, y - to.y)
}

data class MarkupBox(val x: Double, val y: Double, val width: Double, val height: Double)

/**
 * The frame a drawing is made in (`View` of `web/src/lib/gallery/edit/markup.ts`): the photo as the editor shows it, straightened and
 * mirrored but before its quarter turns, in the units it is drawn in. The shared fixture `markup/markup.json` holds every client to
 * the same places. [rotation] is of the turns that come after the frame, in degrees: writing is upright once they are made.
 */
data class MarkupView(
  val width: Double, val height: Double, val degrees: Double = 0.0, val mirrorsAcross: Boolean = false, val mirrorsDown: Boolean = false, val rotation: Int = 0,
) {
  constructor(width: Double, height: Double, degrees: Double, turn: Orientation) :
    this(width, height, degrees, mirrorsAcross = turn.mirrored, rotation = turn.quarterTurns * 90)

  internal val zoom = Straighten.zoom(width, height, degrees)
  private val cosine = cos(degrees * PI / 180)
  private val sine = sin(degrees * PI / 180)

  val isSideways: Boolean get() = rotation % 180 != 0

  /** A thousandth of the photo's long edge, in the frame: what a thickness is counted in. */
  val unit: Double get() = max(width, height) * zoom / 1000

  /** Where a place of the photo is in the frame. */
  fun toFrame(place: MarkupPoint): MarkupPoint {
    val dx = (place.x - 0.5) * width
    val dy = (place.y - 0.5) * height
    val x = (cosine * dx - sine * dy) * zoom + width / 2
    val y = (sine * dx + cosine * dy) * zoom + height / 2
    return MarkupPoint(if (mirrorsAcross) width - x else x, if (mirrorsDown) height - y else y)
  }

  /** The transform (a, b, c, d, x, y) that draws the untouched photo, in the units of the view, in the frame. */
  val photoToFrame: List<Double>
    get() {
      val flipX = if (mirrorsAcross) -zoom else zoom
      val flipY = if (mirrorsDown) -zoom else zoom
      val a = flipX * cosine
      val b = flipY * sine
      val c = -flipX * sine
      val d = flipY * cosine
      return listOf(a, b, c, d, (width - a * width - c * height) / 2, (height - b * width - d * height) / 2)
    }

  /** The transform (a, b, c, d, x, y) that draws the frame on a picture of the whole untouched photo, [across] pixels wide. */
  fun photoMatrix(across: Double): List<Double> {
    val scale = across / width
    val flipX = if (mirrorsAcross) -1.0 else 1.0
    val flipY = if (mirrorsDown) -1.0 else 1.0
    val left = if (mirrorsAcross) width / 2 else -width / 2
    val top = if (mirrorsDown) height / 2 else -height / 2
    return listOf(
      cosine / zoom * flipX * scale, -sine / zoom * flipX * scale, sine / zoom * flipY * scale, cosine / zoom * flipY * scale,
      ((cosine * left + sine * top) / zoom + width / 2) * scale, ((cosine * top - sine * left) / zoom + height / 2) * scale,
    )
  }

  /** The place of the photo that is there in the frame. */
  fun toPhoto(point: MarkupPoint): MarkupPoint {
    val m = photoMatrix(width)
    return MarkupPoint(round((m[0] * point.x + m[2] * point.y + m[4]) / width), round((m[1] * point.x + m[3] * point.y + m[5]) / height))
  }

  /** The points of a mark with two opposite corners, for a box in the frame. */
  fun corners(box: MarkupBox): List<Double> {
    val middle = toPhoto(MarkupPoint(box.x + box.width / 2, box.y + box.height / 2))
    val across = abs(box.width) / 2 / zoom / width
    val down = abs(box.height) / 2 / zoom / height
    return listOf(middle.x - across, middle.y - down, middle.x + across, middle.y + down).map(::round)
  }

  internal companion object {
    val FURTHEST = -4.0..5.0

    /** The server takes nothing further out. */
    fun round(value: Double) = webRound(value.coerceIn(FURTHEST) * 100_000) / 100_000
  }
}

/** How wide a line of text is, in a font of so many units. */
fun interface MarkupMeasure {
  fun width(text: String, font: MarkupFont, size: Double): Double
}

/** The width and height of an emoji as it is drawn: the line it is on has much more room under it than over it. */
fun interface StickerMeasure {
  fun size(emoji: String, size: Double): Pair<Double, Double>
}

/** The shape of an uploaded sticker, by its id: a width and a height. */
fun interface PictureMeasure {
  fun size(id: String): Pair<Double, Double>
}

/** The frame with what is needed to know how large a text is. */
class MarkupCanvas(
  val view: MarkupView, private val sticker: StickerMeasure = StickerMeasure { _, size -> size to size },
  private val picture: PictureMeasure = PictureMeasure { 1.0 to 1.0 }, private val measure: MarkupMeasure,
) {
  /** How much room a text or a sticker takes, upright: its width and height. */
  fun textSize(mark: MarkupMark): Pair<Double, Double> {
    if (mark.picture != null) {
      val (width, height) = picture.size(mark.picture)
      val scale = mark.width * view.unit / max(width, height)
      return width * scale to height * scale
    }
    val size = mark.width * view.unit
    if (mark.isSticker) return sticker.size(mark.text.orEmpty(), size)
    val lines = mark.text.orEmpty().split('\n')
    return lines.maxOf { measure.width(it, mark.font ?: MarkupFont.Plain, size) } to lines.size * size * LINE_HEIGHT
  }

  /** What a mark covers in the frame, without the thickness of its lines. */
  fun box(mark: MarkupMark): MarkupBox {
    if (mark.kind == MarkupKind.Lens) return LensFace(mark, view).box(view)
    val points = MarkupMark.places(mark.points)
    val first = points.firstOrNull() ?: return MarkupBox(0.0, 0.0, 0.0, 0.0)
    if (mark.kind.isLine) {
      val places = points.map(view::toFrame)
      val left = places.minOf { it.x }
      val top = places.minOf { it.y }
      return MarkupBox(left, top, places.maxOf { it.x } - left, places.maxOf { it.y } - top)
    }
    val other = points.getOrElse(1) { first }
    var middle = view.toFrame(MarkupPoint((first.x + other.x) / 2, (first.y + other.y) / 2))
    var width = abs(other.x - first.x) * view.width * view.zoom
    var height = abs(other.y - first.y) * view.height * view.zoom
    if (mark.kind.isSized) {
      val (across, down) = textSize(mark)
      width = if (view.isSideways) down else across
      height = if (view.isSideways) across else down
    } else if (mark.kind == MarkupKind.Magnifier) {
      middle = view.toFrame(first)
      width = 2 * hypot(width, height)
      height = width
    }
    return MarkupBox(middle.x - width / 2, middle.y - height / 2, width, height)
  }

  /**
   * The highest mark at a place of the frame, or nearer to it than [slack]; null where there is none. Lenses are changed by themselves,
   * or they would be over all others.
   */
  fun indexOf(marks: List<MarkupMark>, at: MarkupPoint, slack: Double, isLenses: Boolean = false): Int? =
    marks.indexOfLast { (it.kind == MarkupKind.Lens) == isLenses && isOn(it, at, slack) }.takeIf { it >= 0 }

  private fun isOn(mark: MarkupMark, p: MarkupPoint, slack: Double): Boolean {
    if (!mark.kind.isLine) {
      val b = box(mark)
      return p.x > b.x - slack && p.x < b.x + b.width + slack && p.y > b.y - slack && p.y < b.y + b.height + slack
    }
    val reach = mark.width * view.unit / 2 + slack
    val points = MarkupMark.places(mark.points).map(view::toFrame)
    return points.indices.any { i ->
      val from = points[i]
      val to = points.getOrElse(i + 1) { from }
      val dx = to.x - from.x
      val dy = to.y - from.y
      val length = dx * dx + dy * dy
      val near = if (length == 0.0) 0.0 else (((p.x - from.x) * dx + (p.y - from.y) * dy) / length).coerceIn(0.0, 1.0)
      hypot(from.x + near * dx - p.x, from.y + near * dy - p.y) < reach
    }
  }

  companion object {
    const val LINE_HEIGHT = 1.2
  }
}

/** The neat shape that a line drawn by hand looks like. */
data class NeatShape(val kind: MarkupKind, val from: MarkupPoint, val to: MarkupPoint) {
  companion object {
    /** Null when it looks like none. */
    fun of(points: List<MarkupPoint>): NeatShape? {
      if (points.size <= 2) return null
      val start = points.first()
      val end = points.last()
      val left = points.minOf { it.x }
      val top = points.minOf { it.y }
      val right = points.maxOf { it.x }
      val bottom = points.maxOf { it.y }
      val size = hypot(right - left, bottom - top)
      if (size < 24) return null

      if (start.distance(end) < size * 0.25) {
        var area = 0.0
        points.forEachIndexed { i, p ->
          val next = points[(i + 1) % points.size]
          area += p.x * next.y - next.x * p.y
        }
        val whole = (right - left) * (bottom - top)
        val share = abs(area / 2) / (if (whole == 0.0) 1.0 else whole)
        // Something that folds back on itself, like a crossed out word, is no shape.
        if (share < 0.5) return null
        // A circle fills 79% of the box around it.
        return NeatShape(if (share > 0.87) MarkupKind.Box else MarkupKind.Oval, MarkupPoint(left, top), MarkupPoint(right, bottom))
      }

      var tip = 0
      points.forEachIndexed { i, p -> if (start.distance(p) > start.distance(points[tip])) tip = i }
      val far = points[tip]
      val length = start.distance(far)
      val strays = points.take(tip).any { p ->
        abs((far.x - start.x) * (start.y - p.y) - (start.x - p.x) * (far.y - start.y)) / length > length * 0.12
      }
      if (strays) return null
      // The head of an arrow goes back from its tip.
      val hasHead = tip < points.size - 1 && far.distance(end) > size * 0.05
      return NeatShape(if (hasHead) MarkupKind.Arrow else MarkupKind.Line, start, far)
    }
  }
}

/** What is drawn on a photo, as the server holds it. */
data class MarkupRead(
  val marks: List<MarkupMark> = emptyList(),
  /** Something this app cannot draw: sent back without it, it would be gone. */
  val hasUnknown: Boolean = false,
  /** The files of the uploaded stickers on it, by their ids. */
  val pictures: Map<String, ByteArray> = emptyMap(),
)

/** A drawing with the pictures of it that the server lays on the photo: PNGs of the whole photo before all its edits. */
class MarkupUpload(
  val marks: List<MarkupMark>,
  /** What the highlighter and the lenses drew that darkens the photo. */
  val highlight: ByteArray?,
  val ink: ByteArray,
  /** What each of [marks] bends in the photo. */
  val bends: List<List<LensBend>> = emptyList(),
)

/** Makes the pictures of a drawing: only this device has the fonts. [longest] is the photo's long edge in pixels. */
fun interface MarkupDrawer {
  suspend fun draw(marks: List<MarkupMark>, view: MarkupView, longest: Int): MarkupUpload
}
