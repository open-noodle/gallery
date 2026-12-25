package de.opennoodle.gallery.ui.editing

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import de.opennoodle.gallery.core.rest.editor.Lens
import de.opennoodle.gallery.core.rest.editor.LensArt
import de.opennoodle.gallery.core.rest.editor.LensFace
import de.opennoodle.gallery.core.rest.editor.LensId
import de.opennoodle.gallery.core.rest.editor.LensMood
import de.opennoodle.gallery.core.rest.editor.LensSpot
import de.opennoodle.gallery.core.rest.editor.MarkupColor
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.core.rest.editor.PhotoPatch
import de.opennoodle.gallery.core.rest.editor.shapes
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A picture that lenses are made of: shapes on a small canvas. Its sides are not called `width` and `height`: a canvas has
 * those too, and inside of its blocks they would be meant.
 */
internal class LensPicture private constructor(private val wide: Double, private val tall: Double, private val shapes: List<Pair<Path, Paint>>) {
  val isEmpty: Boolean get() = shapes.isEmpty()

  /** Around a place, [across] wide. */
  fun draw(on: Canvas, x: Double, y: Double, across: Double, turn: Double = 0.0, squeeze: Double = 1.0) = on.withSave {
    translate(x.toFloat(), y.toFloat())
    scale(squeeze.toFloat(), 1f)
    rotate((turn * 180 / PI).toFloat())
    val part = (across / wide).toFloat()
    scale(part, part)
    translate((-wide / 2).toFloat(), (-tall / 2).toFloat())
    // What is outside of it is not drawn on the web either.
    clipRect(0f, 0f, wide.toFloat(), tall.toFloat())
    for ((path, paint) in shapes) drawPath(path, paint)
  }

  companion object {
    private val all = LensArt.entries.associateWith { lazy { read(it.shapes) } }

    fun of(art: LensArt): LensPicture = all.getValue(art).value

    /** `width height|f rrggbbaa path|s rrggbbaa width cap join path` */
    private fun read(text: String): LensPicture {
      val parts = text.split('|')
      val (width, height) = parts[0].split(' ').map { it.toDouble() }
      return LensPicture(width, height, parts.drop(1).map { shape(it.split(' ')) })
    }

    private fun shape(words: List<String>): Pair<Path, Paint> {
      val rgba = words[1].toLong(16)
      val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (rgba ushr 8 or (rgba and 255 shl 24)).toInt() }
      if (words[0] == "f") return path(words.drop(2)) to paint
      paint.style = Paint.Style.STROKE
      paint.strokeWidth = words[2].toFloat()
      paint.strokeCap = if (words[3] == "round") Paint.Cap.ROUND else Paint.Cap.BUTT
      paint.strokeJoin = if (words[4] == "round") Paint.Join.ROUND else Paint.Join.MITER
      return path(words.drop(5)) to paint
    }

    private fun path(words: List<String>) = Path().apply {
      var at = 0
      fun next() = words[at++].toFloat()
      while (at < words.size) {
        when (val command = words[at++]) {
          "M" -> moveTo(next(), next())
          "L" -> lineTo(next(), next())
          "C" -> cubicTo(next(), next(), next(), next(), next(), next())
          "Z" -> close()
          else -> error("no command $command")
        }
      }
    }
  }
}

/** Draws lenses as `web/src/lib/gallery/edit/lens-drawing.ts` does. */
object LensDrawing {
  private fun inked(hex: String, opacity: Double = 1.0) = MarkupColor.rgb(hex) or ((opacity * 255).roundToInt().coerceIn(0, 255) shl 24)

  private fun matrix(m: List<Double>) = Matrix().apply {
    val (a, b, c, d) = m.map { it.toFloat() }
    setValues(floatArrayOf(a, c, m[4].toFloat(), b, d, m[5].toFloat(), 0f, 0f, 1f))
  }

  /** Draws as one picture that is let through by so much. */
  private inline fun through(opacity: Double, on: Canvas, darkens: Boolean = false, draw: Canvas.() -> Unit) {
    if (opacity >= 100 && !darkens) return on.withSave(draw)
    val paint = Paint().apply {
      alpha = (opacity / 100 * 255).roundToInt().coerceIn(0, 255)
      if (darkens) blendMode = BlendMode.MULTIPLY
    }
    val count = on.saveLayer(null, paint)
    try {
      on.draw()
    } finally {
      on.restoreToCount(count)
    }
  }

  /** In the units of the view, on the untouched photo. */
  private inline fun onPhoto(view: MarkupView, on: Canvas, draw: Canvas.() -> Unit) = on.withSave {
    concat(matrix(view.photoToFrame))
    draw()
  }

  // Moods

  /**
   * What the lenses do to the whole photo, under every mark: each lens once, however many faces have it. A unit of the frame is
   * [scale] pixels.
   */
  internal fun moods(marks: List<MarkupMark>, view: MarkupView, layer: MarkupDrawing.Layer, on: Canvas, scale: Double) {
    for (mark in marks.filter { it.lens != null }.distinctBy { it.lens }) {
      val mood = mark.lens?.lens?.mood ?: continue
      onPhoto(view, on) { if (layer == MarkupDrawing.Layer.Highlight) tint(mood, mark.opacity / 100, view, this) else mood(mood, mark.opacity, view, this, scale) }
    }
  }

  private fun fill(view: MarkupView, on: Canvas, paint: Paint) = on.drawRect(0f, 0f, view.width.toFloat(), view.height.toFloat(), paint)

  private fun tint(mood: LensMood, part: Double, view: MarkupView, on: Canvas) {
    val tint = mood.tint ?: return
    fill(view, on, Paint().apply {
      color = inked(tint, part)
      blendMode = BlendMode.MULTIPLY
    })
  }

  private fun mood(mood: LensMood, opacity: Double, view: MarkupView, on: Canvas, scale: Double) {
    val part = opacity / 100
    mood.haze?.let { haze -> fill(view, on, Paint().apply { color = inked(haze, mood.hazeOpacity * part) }) }
    if (mood.hasBlinds) through(opacity, on) { blinds(view, this) }
    if (mood.grain > 0) grain(view, mood.grain * part, on, scale * view.photoToFrame.let { (a, b) -> hypot(a, b) })
    if (mood.hasScratches) scratches(view, part, on)
  }

  /** Bars of light, softer at their edges, with the darker frame of the window between them. */
  private fun blinds(view: MarkupView, on: Canvas) {
    val step = max(view.width, view.height) / 13
    val top = -view.height * .7
    val bottom = top + ceil(view.height * 1.4 / step) * step
    val light = inked("#ffb77a", .5)
    val dark = inked("#ffb77a", .0)
    val bars = Paint().apply {
      shader = LinearGradient(
        0f, top.toFloat(), 0f, (top + step).toFloat(), intArrayOf(dark, dark, light, light, dark, dark), floatArrayOf(0f, .08f, .24f, .62f, .78f, 1f), Shader.TileMode.REPEAT,
      )
    }
    on.translate((view.width / 2).toFloat(), (view.height / 2).toFloat())
    on.rotate((-.06 * 180 / PI).toFloat())
    val left = -view.width * .62
    val reach = view.width * 1.24
    for ((from, share) in listOf(.0 to .2, .22 to .4, .64 to .36)) {
      on.drawRect((left + from * reach).toFloat(), top.toFloat(), (left + (from + share) * reach).toFloat(), bottom.toFloat(), bars)
    }
  }

  /** Few steps, repeated: noise would otherwise make a picture too large to send. */
  private val grainTile: Bitmap by lazy {
    val pixels = IntArray(GRAIN * GRAIN) { i ->
      val alpha = listOf(0, 128, 255)[(Lens.chance(i, 22) * 3).toInt()]
      (alpha shl 24) or if (Lens.chance(i, 21) > .5) 0xffffff else 0
    }
    createBitmap(GRAIN, GRAIN).apply { setPixels(pixels, 0, GRAIN, 0, 0, GRAIN, GRAIN) }
  }

  private fun grain(view: MarkupView, opacity: Double, on: Canvas, scale: Double) {
    // Whole pixels, or it would be washed out.
    val cell = max((max(view.width, view.height) * scale / 1500).roundToInt(), 1)
    val part = (cell / scale).toFloat()
    fill(view, on, Paint().apply {
      isFilterBitmap = false
      alpha = (opacity * 255).roundToInt().coerceIn(0, 255)
      shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { setLocalMatrix(Matrix().apply { setScale(part, part) }) }
    })
  }

  private fun scratches(view: MarkupView, opacity: Double, on: Canvas) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeCap = Paint.Cap.ROUND
    }
    for (i in 0 until 26) {
      val x = Lens.chance(i, 11) * view.width
      val y = Lens.chance(i, 12) * view.height
      val length = view.width * (.004 + Lens.chance(i, 13).pow(3) * .035)
      val angle = Lens.chance(i, 14) * 2 * PI
      paint.color = inked("#fffaf0", (.45 + Lens.chance(i, 15) * .5) * opacity)
      paint.strokeWidth = (view.width * (.0012 + Lens.chance(i, 16) * .0018)).toFloat()
      val line = Path().apply {
        moveTo(x.toFloat(), y.toFloat())
        quadTo(
          (x + cos(angle + .6) * length * .6).toFloat(), (y + sin(angle + .6) * length * .6).toFloat(),
          (x + cos(angle) * length).toFloat(), (y + sin(angle) * length).toFloat(),
        )
      }
      on.drawPath(line, paint)
    }
  }

  // One face

  internal fun lens(mark: MarkupMark, view: MarkupView, layer: MarkupDrawing.Layer, on: Canvas) {
    val lens = mark.lens?.lens ?: return
    val isInk = layer == MarkupDrawing.Layer.Ink
    if (!isInk && !lens.hasBlush) return
    val face = LensFace(mark, view)
    through(mark.opacity, on, darkens = !isInk) {
      onPhoto(view, this) {
        val c = face.cosine * face.size
        val s = face.sine * face.size
        concat(matrix(listOf(c, s, -s, c, face.x, face.y)))
        if (lens.hasBlush) if (isInk) freckles(this) else cheeks(this)
        if (isInk) {
          lens.spots?.let { spots(LensPicture.of(it), this) }
          for (part in lens.parts) LensPicture.of(part.art).draw(this, part.x, part.y, part.width, part.turn)
        }
      }
      if (isInk) below(mark, lens, face, view, this)
    }
  }

  private fun spots(picture: LensPicture, on: Canvas) = LensSpot.all.forEachIndexed { i, spot ->
    // Narrower towards the side of the face, as if they were painted on it.
    val squeeze = sqrt(max(.12, 1 - (spot.x / 1.25) * (spot.x / 1.25)))
    picture.draw(on, spot.x, spot.y, .36 * spot.size, (Lens.chance(i, 9) - .5) * .9, squeeze)
  }

  private fun freckles(on: Canvas) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inked("#7a3b24", .5) }
    val all = Path()
    for (i in 0 until 26) all.addCircle(((Lens.chance(i, 7) - .5) * 2).toFloat(), (.4 + Lens.chance(i, 8) * .42).toFloat(), .018f, Path.Direction.CW)
    on.drawPath(all, paint)
  }

  private fun cheeks(on: Canvas) {
    for (x in listOf(-.78f, .78f)) {
      on.drawCircle(x, .62f, .62f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(x, .62f, .62f, inked("#ff8a8a", .6), inked("#ff8a8a", .0), Shader.TileMode.CLAMP)
      })
    }
  }

  private fun below(mark: MarkupMark, lens: Lens, face: LensFace, view: MarkupView, on: Canvas) {
    if (!lens.hasText && lens.below == null) return
    val at = face.below(view)
    on.withSave {
      translate(at.place.x.toFloat(), at.place.y.toFloat())
      rotate((at.angle * 180 / PI).toFloat())
      val art = lens.below
      if (art != null) LensPicture.of(art).draw(this, .0, .0, at.size * .16) else stamp(mark.text.orEmpty(), at.size, this)
    }
  }

  private fun stamp(text: String, size: Double, on: Canvas) {
    val letters = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
      typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
      textSize = (size * .12).toFloat()
      textAlign = Paint.Align.CENTER
      strokeWidth = (size * .012).toFloat()
      strokeJoin = Paint.Join.ROUND
    }
    val y = -(letters.ascent() + letters.descent()) / 2
    letters.style = Paint.Style.STROKE
    letters.color = inked(MarkupColor.Black.hex, .25)
    on.drawText(text, 0f, y, letters)
    letters.style = Paint.Style.FILL
    letters.color = inked("#ffffff")
    on.drawText(text, 0f, y, letters)
  }

  private const val GRAIN = 128
}

/** The face that lenses are chosen by, [side] pixels wide; without [eyes] it is the middle of the photo. */
class LensSample(photo: Bitmap, eyes: List<Double>?, private val side: Int) {
  private val face: Bitmap
  private val points: List<Double>

  init {
    val width = photo.width.toDouble()
    val height = photo.height.toDouble()
    val half = .5 / SHOWN
    var at = listOf(.5 - half, EYES_AT, .5 + half, EYES_AT)
    var part = min(width, height)
    var left = (width - part) / 2
    var top = (height - part) / 2
    if (eyes != null && eyes.size >= 4) {
      val x = listOf(eyes[0] * width, eyes[2] * width)
      val y = listOf(eyes[1] * height, eyes[3] * height)
      part = min(hypot(x[1] - x[0], y[1] - y[0]) * SHOWN, part).coerceAtLeast(1.0)
      left = ((x[0] + x[1] - part) / 2).coerceIn(.0, width - part)
      top = ((y[0] + y[1]) / 2 - part * EYES_AT).coerceIn(.0, height - part)
      at = listOf((x[0] - left) / part, (y[0] - top) / part, (x[1] - left) / part, (y[1] - top) / part)
    }
    points = at
    // Whole pixels, as many as there are of it.
    val edge = part.toInt().coerceAtLeast(1)
    val cut = Bitmap.createBitmap(photo, left.toInt().coerceAtMost(photo.width - edge), top.toInt().coerceAtMost(photo.height - edge), edge, edge)
    face = createBitmap(side, side)
    Canvas(face).drawBitmap(cut.shrunk(side), null, RectF(0f, 0f, side.toFloat(), side.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
  }

  /** The face with a lens on it; without one it is alone. */
  fun with(lens: LensId?, text: String): Bitmap {
    if (lens == null) return face
    val made = createBitmap(side, side)
    val mark = MarkupMark(MarkupKind.Lens, points, text = text, lens = lens)
    val pixels = IntArray(side * side).also { face.getPixels(it, 0, side, 0, 0, side, side) }
    PhotoPatch.draw(pixels, side, side, PhotoPatch.of(listOf(mark), side.toDouble(), side.toDouble()), .0)
    made.setPixels(pixels, 0, side, 0, 0, side, side)
    MarkupDrawing.draw(listOf(mark), MarkupDrawing.canvas(MarkupView(side.toDouble(), side.toDouble())), Canvas(made))
    return made
  }

  private companion object {
    /** How many times the distance between the eyes is shown of a face, and how far down they are, as hats need the room. */
    const val SHOWN = 4.8
    const val EYES_AT = .56
  }
}
