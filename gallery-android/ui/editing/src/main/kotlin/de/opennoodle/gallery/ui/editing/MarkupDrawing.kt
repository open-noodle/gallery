package de.opennoodle.gallery.ui.editing

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import de.opennoodle.gallery.core.rest.editor.LensBend
import de.opennoodle.gallery.core.rest.editor.MarkupCanvas
import de.opennoodle.gallery.core.rest.editor.MarkupColor
import de.opennoodle.gallery.core.rest.editor.MarkupFont
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupPoint
import de.opennoodle.gallery.core.rest.editor.MarkupUpload
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.core.rest.editor.Orientation
import de.opennoodle.gallery.core.rest.editor.PhotoPatch
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws what is marked on a photo, as `drawMarks` in `web/src/lib/gallery/edit/markup.ts` does, so that a drawing looks the same
 * wherever it was made.
 */
object MarkupDrawing {
  /** [Highlight] darkens what is under it, like a real highlighter, so that writing stays readable; [Ink] lies on it. */
  enum class Layer { Highlight, Ink }

  /** What only darkens cannot be seen on a dark photo, so a highlighter also leaves this much of its colour as ink. */
  private const val HIGHLIGHTER_INK = .5

  /** The largest picture the server takes, along its long edge and as base64. */
  private const val MOST_EDGE = 4096
  private const val MOST_LETTERS = 4_400_000

  fun canvas(view: MarkupView) = MarkupCanvas(view, Stickers::size, StickerPictures::size) { text, font, size -> lettering(font, size).measureText(text).toDouble() }

  // Pictures

  /**
   * The marks with the pictures of them that the server lays on the photo: only this device has the fonts. [view] is of the photo's
   * own shape, [longest] its long edge in pixels. Throws where they cannot be drawn.
   */
  fun upload(marks: List<MarkupMark>, view: MarkupView, longest: Int, mostLetters: Int = MOST_LETTERS): MarkupUpload = try {
    requirePictures(marks)
    val edge = min(longest, MOST_EDGE)
    val highlight = if (marks.any { it.darkens }) png(marks, view, Layer.Highlight, edge, mostLetters) else null
    MarkupUpload(marks, highlight, png(marks, view, Layer.Ink, edge, mostLetters), marks.map { LensBend.of(it, view) })
  } catch (e: OutOfMemoryError) {
    throw IOException("no room for the pictures of a drawing", e)
  }

  /** An uploaded sticker that is not here yet would be missing in what is saved. */
  fun requirePictures(marks: List<MarkupMark>) {
    if (marks.any { it.picture != null && StickerPictures[it.picture] == null }) throw IOException("a sticker has no picture")
  }

  /** One layer on the whole photo before all its edits, smaller where it would be too much for the server. */
  private fun png(marks: List<MarkupMark>, view: MarkupView, layer: Layer, longest: Int, mostLetters: Int): ByteArray {
    var edge = longest.toDouble()
    while (edge >= 1) {
      val picture = picture(marks, view, layer, edge)
      val file = ByteArrayOutputStream()
      val isWritten = picture.compress(Bitmap.CompressFormat.PNG, 100, file)
      picture.recycle()
      if (!isWritten) break
      if ((file.size() + 2) / 3 * 4 <= mostLetters) return file.toByteArray()
      edge *= .75
    }
    throw IOException("the drawing could not be written")
  }

  fun picture(marks: List<MarkupMark>, view: MarkupView, layer: Layer, longest: Double): Bitmap {
    val scale = longest / max(view.width, view.height)
    val made = createBitmap(max((view.width * scale).roundToInt(), 1), max((view.height * scale).roundToInt(), 1))
    val m = view.photoMatrix(made.width.toDouble()).map { it.toFloat() }
    Canvas(made).apply {
      concat(Matrix().apply { setValues(floatArrayOf(m[0], m[2], m[4], m[1], m[3], m[5], 0f, 0f, 1f)) })
      draw(marks, canvas(view), layer, this, scale)
    }
    return made
  }

  /**
   * Everything on a straightened and coloured photo before its crop, mirroring and turns, as the server lays it: lenses bend it,
   * magnifiers show that, the highlighter darkens it, and the ink lies on top. [photo] is drawn on.
   */
  fun lay(marks: List<MarkupMark>, photo: Bitmap, degrees: Double, turn: Orientation) {
    val width = photo.width.toDouble()
    val height = photo.height.toDouble()
    val level = MarkupView(width, height, degrees)
    for (patch in PhotoPatch.of(marks, width, height)) {
      val part = patch.part(level) ?: continue
      val pixels = IntArray(part.width * part.height)
      photo.getPixels(pixels, 0, part.width, part.left, part.top, part.width, part.height)
      photo.setPixels(patch.made(pixels, part, level), 0, part.width, part.left, part.top, part.width, part.height)
    }
    Canvas(photo).apply {
      // The frame that is drawn in is mirrored already.
      if (turn.mirrored) {
        translate(photo.width.toFloat(), 0f)
        scale(-1f, 1f)
      }
      draw(marks, canvas(MarkupView(width, height, degrees, turn)), this)
    }
  }

  // Marks

  /**
   * Both layers, on a photo that lets nothing through: there the highlighter darkens it stroke by stroke. In the units of the frame, of
   * which each is [scale] pixels.
   */
  fun draw(marks: List<MarkupMark>, canvas: MarkupCanvas, on: Canvas, scale: Double = 1.0) {
    draw(marks, canvas, Layer.Highlight, on, scale)
    draw(marks, canvas, Layer.Ink, on, scale)
  }

  private fun draw(marks: List<MarkupMark>, canvas: MarkupCanvas, layer: Layer, on: Canvas, scale: Double) {
    LensDrawing.moods(marks, canvas.view, layer, on, scale)
    for (mark in marks) {
      if (mark.kind == MarkupKind.Lens) LensDrawing.lens(mark, canvas.view, layer, on)
      else if (mark.kind == MarkupKind.Highlighter && layer == Layer.Ink) draw(mark.copy(opacity = mark.opacity * HIGHLIGHTER_INK), canvas, layer, on, scale)
      else if ((mark.kind == MarkupKind.Highlighter) == (layer == Layer.Highlight)) draw(mark, canvas, layer, on, scale)
    }
  }

  private fun opaque(hex: String) = MarkupColor.rgb(hex) or (255 shl 24)

  private fun draw(mark: MarkupMark, canvas: MarkupCanvas, layer: Layer, on: Canvas, scale: Double) {
    val view = canvas.view
    val line = max(mark.width * view.unit, .5)
    val solid = (mark.opacity / 100 * 255).roundToInt().coerceIn(0, 255)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = opaque(mark.color)
      alpha = solid
      style = Paint.Style.STROKE
      strokeWidth = line.toFloat()
      strokeCap = Paint.Cap.ROUND
      strokeJoin = Paint.Join.ROUND
    }

    if (mark.kind.isLine) {
      val points = MarkupMark.places(mark.points).map(view::toFrame)
      if (points.isEmpty()) return
      if (mark.kind == MarkupKind.Highlighter) {
        // One stroke over another gets darker, as on paper.
        if (layer == Layer.Highlight) paint.blendMode = BlendMode.MULTIPLY
        paint.strokeCap = if (points.size == 1) Paint.Cap.SQUARE else Paint.Cap.BUTT
      }
      when {
        mark.kind == MarkupKind.Arrow && points.size > 1 -> on.drawPath(arrow(points[0], points[1], max(line * 3.4, 9 * view.unit)), paint)
        // Four thin lines that wander a little apart look like graphite.
        mark.kind == MarkupKind.Pencil -> for (one in 0 until 4) {
          paint.alpha = (solid * .42).roundToInt()
          paint.strokeWidth = (line * (.7 - one * .1)).toFloat()
          val apart = points.mapIndexed { i, p ->
            MarkupPoint(p.x + sin(i * 12.9 + one * 78) * line * .22, p.y + cos(i * 7.7 + one * 37) * line * .22)
          }
          on.drawPath(trace(apart), paint)
        }
        else -> on.drawPath(trace(points), paint)
      }
      return
    }

    val box = canvas.box(mark)
    val lies = mark.kind.isUpright && view.isSideways
    val width = if (lies) box.height else box.width
    val height = if (lies) box.width else box.height
    on.withSave {
      translate((box.x + box.width / 2).toFloat(), (box.y + box.height / 2).toFloat())
      if (mark.kind.isUpright) rotate(-view.rotation.toFloat())
      when (mark.kind) {
        MarkupKind.Text -> if (mark.isSticker) Stickers.draw(mark.text.orEmpty(), mark.width * view.unit, solid, this, scale) else text(mark, canvas, solid, paint, this)
        MarkupKind.Picture -> StickerPictures.draw(mark.picture.orEmpty(), mark.width * view.unit, solid, this)
        // Only its ring: what it shows is worked out from the pixels of the photo.
        MarkupKind.Magnifier -> drawCircle(0f, 0f, (width / 2).toFloat(), paint)
        MarkupKind.Signature -> mark.strokes.orEmpty().forEach { stroke ->
          drawPath(trace(MarkupMark.places(stroke).map { MarkupPoint((it.x - .5) * width, (it.y - .5) * height) }), paint)
        }
        else -> {
          val outline = outline(mark.kind, width.toFloat(), height.toFloat(), line.toFloat())
          if (mark.filled) {
            paint.style = Paint.Style.FILL
            drawPath(outline, paint)
            paint.style = Paint.Style.STROKE
          }
          drawPath(outline, paint)
        }
      }
    }
  }

  private fun arrow(from: MarkupPoint, to: MarkupPoint, head: Double) = Path().apply {
    val angle = atan2(to.y - from.y, to.x - from.x)
    moveTo(from.x.toFloat(), from.y.toFloat())
    lineTo(to.x.toFloat(), to.y.toFloat())
    for (side in listOf(-.55, .55)) {
      moveTo(to.x.toFloat(), to.y.toFloat())
      lineTo((to.x - head * cos(angle + side)).toFloat(), (to.y - head * sin(angle + side)).toFloat())
    }
  }

  /** A smooth line through places. */
  private fun trace(points: List<MarkupPoint>) = Path().apply {
    val first = points.firstOrNull() ?: return@apply
    val last = points.last()
    moveTo(first.x.toFloat(), first.y.toFloat())
    // A dot: a line without a length is not drawn.
    if (points.size == 1) lineTo((first.x + .01).toFloat(), first.y.toFloat())
    for (i in 1 until points.size - 1) {
      val p = points[i]
      val next = points[i + 1]
      quadTo(p.x.toFloat(), p.y.toFloat(), ((p.x + next.x) / 2).toFloat(), ((p.y + next.y) / 2).toFloat())
    }
    if (points.size > 1) lineTo(last.x.toFloat(), last.y.toFloat())
  }

  /** Around the middle. */
  private fun outline(kind: MarkupKind, width: Float, height: Float, line: Float) = Path().apply {
    val left = -width / 2
    val top = -height / 2
    when (kind) {
      MarkupKind.Box -> minOf(line, width / 4, height / 4).let { addRoundRect(left, top, -left, -top, it, it, Path.Direction.CW) }
      MarkupKind.Oval -> addOval(left, top, -left, -top, Path.Direction.CW)
      MarkupKind.Star -> {
        for (i in 0 until 10) {
          val reach = if (i % 2 == 0) .5 else .21
          val angle = i * PI / 5 - PI / 2
          val x = (cos(angle) * reach * width).toFloat()
          val y = (sin(angle) * reach * height).toFloat()
          if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
      }
      MarkupKind.Bubble -> {
        val right = -left
        val bottom = top + height * .8f
        val round = min(width, height) * .48f
        arcTo(right - round, top, right, top + round, -90f, 90f, true)
        arcTo(right - round, bottom - round, right, bottom, 0f, 90f, false)
        lineTo(left + width * .42f, bottom)
        lineTo(left + width * .16f, top + height)
        lineTo(left + width * .22f, bottom)
        arcTo(left, bottom - round, left + round, bottom, 90f, 90f, false)
        arcTo(left, top, left + round, top + round, 180f, 90f, false)
        close()
      }
      else -> Unit
    }
  }

  // Text

  private fun text(mark: MarkupMark, canvas: MarkupCanvas, solid: Int, paint: Paint, on: Canvas) {
    val size = mark.width * canvas.view.unit
    var ink = mark.color
    if (mark.filled) {
      val (width, height) = canvas.textSize(mark)
      val x = (width / 2 + size * .35).toFloat()
      val y = (height / 2 + size * .1).toFloat()
      val corner = (size * .3).toFloat()
      paint.style = Paint.Style.FILL
      on.drawRoundRect(-x, -y, x, y, corner, corner, paint)
      ink = if (MarkupColor.isDark(mark.color)) MarkupColor.White.hex else MarkupColor.Black.hex
    }
    val letters = lettering(mark.font ?: MarkupFont.Plain, size).apply {
      color = opaque(ink)
      alpha = solid
      textAlign = Paint.Align.CENTER
    }
    val tall = letters.fontMetrics
    val lines = mark.text.orEmpty().split('\n')
    lines.forEachIndexed { i, words ->
      val middle = (i - (lines.size - 1) / 2.0) * size * MarkupCanvas.LINE_HEIGHT
      on.drawText(words, 0f, (middle - (tall.ascent + tall.descent) / 2).toFloat(), letters)
    }
  }

  private fun lettering(font: MarkupFont, size: Double) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
    textSize = size.toFloat()
    typeface = typeface(font)
    if (font == MarkupFont.Round) {
      // Android has no font with round ends: a line around the letters makes them round.
      style = Paint.Style.FILL_AND_STROKE
      strokeWidth = textSize * .07f
      strokeJoin = Paint.Join.ROUND
    }
  }

  /** Letters a font does not have are taken from another one, as everywhere on the device. */
  fun typeface(font: MarkupFont): Typeface = when (font) {
    MarkupFont.Plain -> Typeface.DEFAULT_BOLD
    // Thinner, as the line around its letters makes them bold.
    MarkupFont.Round -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
    MarkupFont.Serif -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
    MarkupFont.Hand -> Typeface.create("cursive", Typeface.BOLD)
    MarkupFont.Typed -> Typeface.create("serif-monospace", Typeface.BOLD)
  }
}
