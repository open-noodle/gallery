package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withScale
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageBox
import de.opennoodle.gallery.core.model.create.CollageDesign
import de.opennoodle.gallery.core.model.create.CollageFont
import de.opennoodle.gallery.core.model.create.CollageFrame
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CollagePoint
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CollageTitlePlace
import de.opennoodle.gallery.core.model.create.CollageView
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.ui.editing.MarkupDrawing
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws a collage, the same as the web's `collage-draw.ts`. The page on screen and the saved photo are one drawing at two scales, [width]
 * pixels wide. In parts, so that a large photo need not stay in memory after it is drawn: [begin], each [photo], [end].
 */
internal class CollageDrawing(private val design: CollageDesign, private val frames: List<CollageFrame>, width: Double) {
  /** Pixels of a unit of the page. */
  private val scale = (width / Collage.PAGE_WIDTH).toFloat()

  /** The background, and all paper: a strip's lies under several photos. */
  fun begin(canvas: Canvas) {
    val page = Paint().apply { color = opaque(design.background) }
    // A hair more than the page: no edge is left when its height is no whole number of pixels.
    canvas.drawRect(0f, 0f, Collage.PAGE_WIDTH.toFloat() * scale, (design.page.height + 1).toFloat() * scale, page)
    for (frame in frames) {
      val paper = frame.paper ?: continue
      val turn = Math.toRadians(frame.turn)
      val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        // A shadow turns with what throws it: turned back, it falls down the page.
        setShadowLayer(SHADOW, (SHADOW_DOWN * sin(turn)).toFloat(), (SHADOW_DOWN * cos(turn)).toFloat(), Color.argb(71, 0, 0, 0))
      }
      inFrame(canvas, frame) { box ->
        canvas.drawRect(
          box.left - paper.edge.toFloat(), box.top - paper.edge.toFloat(), box.right + paper.edge.toFloat(), box.bottom + paper.bottom.toFloat(), white,
        )
      }
    }
  }

  /** Without a [picture], a gray place. The edges get darker by a [vignette], from 0 to 100. */
  fun photo(canvas: Canvas, index: Int, picture: Bitmap?, view: CollageView, vignette: Double = 0.0) {
    val frame = frames[index]
    inFrame(canvas, frame) { box ->
      val shape = Path()
      frame.rim?.let { rim -> canvas.drawCircle(0f, 0f, box.width() / 2 + rim.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = opaque(design.background) }) }
      val outline = frame.outline
      if (outline != null) {
        outline.forEachIndexed { corner, point ->
          val x = (point.x - frame.box.x).toFloat() + box.left
          val y = (point.y - frame.box.y).toFloat() + box.top
          if (corner == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
        }
        shape.close()
      } else if (frame.isRound) {
        shape.addOval(box, Path.Direction.CW)
      } else {
        val radius = if (frame.isSquare) 0f else min(design.corners.toFloat(), min(box.width(), box.height()) / 2)
        shape.addRoundRect(box, radius, radius, Path.Direction.CW)
      }
      canvas.clipPath(shape)
      if (picture == null) {
        canvas.drawRect(box, Paint().apply { color = Color.argb(77, 128, 128, 128) })
        return@inFrame
      }
      val size = CollageSize(picture.width.toDouble(), picture.height.toDouble())
      val crop = Collage.crop(size, frame.box, view)
      val zoom = frame.box.width / crop.width
      val left = box.left - crop.x * zoom
      val top = box.top - crop.y * zoom
      val whole = RectF(left.toFloat(), top.toFloat(), (left + size.width * zoom).toFloat(), (top + size.height * zoom).toFloat())
      canvas.drawBitmap(picture, null, whole, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
      if (vignette > 0) canvas.drawRect(box, shade(box, vignette))
    }
  }

  /** What `AdjustPixels` does for a vignette: black, by the fourth power of how far a place is from the middle to a corner of the [box]. */
  private fun shade(box: RectF, vignette: Double) = Paint(Paint.DITHER_FLAG).apply {
    val stops = FloatArray(SHADES + 1) { it / SHADES.toFloat() }
    val colors = IntArray(SHADES + 1) { Color.argb((255 * vignette / 100 * .8 * stops[it].pow(4)).roundToInt(), 0, 0, 0) }
    shader = RadialGradient(0f, 0f, sqrt(2f), colors, stops, Shader.TileMode.CLAMP).apply {
      setLocalMatrix(Matrix().apply { setScale(box.width() / 2, box.height() / 2) })
    }
  }

  /** The title, over everything. */
  fun end(canvas: Canvas) {
    val title = CollageTitle.of(design) ?: return
    canvas.withScale(scale, scale) {
      drawText(title.text, title.middle.x.toFloat(), title.middle.y.toFloat() - (title.paint.ascent() + title.paint.descent()) / 2, title.paint)
    }
  }

  /** With the origin at the middle of a frame, turned with it, in units of the page. */
  private inline fun inFrame(canvas: Canvas, frame: CollageFrame, draw: (RectF) -> Unit) {
    val box = frame.box
    canvas.withScale(scale, scale) {
      translate((box.x + box.width / 2).toFloat(), (box.y + box.height / 2).toFloat())
      rotate(frame.turn.toFloat())
      draw(RectF((-box.width / 2).toFloat(), (-box.height / 2).toFloat(), (box.width / 2).toFloat(), (box.height / 2).toFloat()))
    }
  }

  companion object {
    /** Pixels of the saved photo's longer side: sharp in print. */
    private const val SAVED_SIDE = 3200.0
    private const val QUALITY = 92

    private const val SHADES = 32

    /** As soft as a canvas' blur of 16 in a browser. */
    private const val SHADOW = 13f
    private const val SHADOW_DOWN = 5.0

    /** Letters a font does not have are taken from another one, as everywhere on the device. */
    fun typeface(font: CollageFont): Typeface = when (font) {
      CollageFont.Plain -> Typeface.DEFAULT_BOLD
      CollageFont.Serif -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
      CollageFont.Hand -> Typeface.create("cursive", Typeface.BOLD)
      CollageFont.Typed -> Typeface.create("serif-monospace", Typeface.BOLD)
    }

    /** Black or white, whichever can be read on the background. */
    fun inkOn(background: Int): Int = if (isDark(background)) 0xFFFFFF else 0x18191C

    fun opaque(rgb: Int): Int = rgb or 0xFF000000.toInt()

    fun savedWidth(ratio: Double): Int = (if (ratio >= 1) SAVED_SIDE else SAVED_SIDE * ratio).roundToInt()

    /** White is read on it better than black. */
    fun isDark(background: Int): Boolean = Color.red(background) * .299 + Color.green(background) * .587 + Color.blue(background) * .114 <= 140

    /** Pixels a photo needs on its shorter side to be sharp in its frame. */
    fun side(photo: CreatePhoto, frame: CollageFrame, view: CollageView, scale: Double): Int {
      val fill = max(frame.box.width / photo.size.width, frame.box.height / photo.size.height)
      return ceil(min(photo.size.width, photo.size.height) * fill * view.zoom * scale).toInt()
    }

    /** One photo in memory at a time. */
    suspend fun jpeg(maker: CollageMaker, looks: CollageLooks, marks: List<MarkupMark>, picture: suspend (CreatePhoto, Int) -> Bitmap): ByteArray {
      MarkupDrawing.requirePictures(marks)
      val page = draw(maker, looks, marks, picture)
      try {
        val file = ByteArrayOutputStream()
        check(page.compress(Bitmap.CompressFormat.JPEG, QUALITY, file))
        return file.toByteArray()
      } finally {
        page.recycle()
      }
    }

    internal suspend fun draw(
      maker: CollageMaker, looks: CollageLooks = CollageLooks(), marks: List<MarkupMark> = emptyList(), picture: suspend (CreatePhoto, Int) -> Bitmap,
    ): Bitmap {
      val width = savedWidth(maker.design.ratio)
      val frames = maker.frames
      val page = createBitmap(width, (width / maker.design.ratio).roundToInt())
      val canvas = Canvas(page)
      val drawing = CollageDrawing(maker.design, frames, width.toDouble())
      drawing.begin(canvas)
      maker.chosen.forEachIndexed { index, id ->
        currentCoroutineContext().ensureActive()
        val photo = maker.photos.first { it.id == id }
        val view = maker.viewOf(id)
        val look = looks.of(id)
        val whole = picture(photo, side(photo, frames[index], view, width / Collage.PAGE_WIDTH))
        drawing.photo(canvas, index, if (look.look == null) whole.software() else whole.coloured(look.colours), view, look.vignette)
      }
      drawing.end(canvas)
      MarkupDrawing.draw(marks, MarkupDrawing.canvas(MarkupView(page.width.toDouble(), page.height.toDouble())), canvas)
      return page
    }
  }
}

/** The words of a page, as large as they fit, and where they are. */
internal class CollageTitle private constructor(val text: String, val paint: Paint, val middle: CollagePoint, val hasShadow: Boolean) {
  /** Of the letters, in units of the page. */
  val size: Double get() = paint.textSize.toDouble()

  /** Where it is, in units of the page. */
  val box: CollageBox = paint.measureText(text).toDouble().let { CollageBox(middle.x - it / 2, middle.y - size * .65, it, size * 1.3) }

  companion object {
    fun of(design: CollageDesign): CollageTitle? {
      val page = design.page
      if (!page.hasTitle) return null
      val room = page.titleBox
      val text = design.title.trim()
      val isFree = design.titlePlace == CollageTitlePlace.Free
      val ink = design.titleColor ?: if (isFree) 0xFFFFFF else CollageDrawing.inkOn(design.background)
      // Light letters on a photo have to be readable on a light one.
      val hasShadow = isFree && !CollageDrawing.isDark(ink)
      val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = CollageDrawing.typeface(design.titleFont)
        color = CollageDrawing.opaque(ink)
        textAlign = Paint.Align.CENTER
        // Its band is not as high as the largest letters on a low page.
        textSize = (if (isFree) design.titleSize else min(design.titleSize, room.height * 2 / 3)).toFloat()
        val wide = measureText(text)
        if (wide > room.width) textSize *= room.width.toFloat() / wide
        // Fonts are not exactly as wide in every size: what is still too wide is pressed together, as a browser does.
        textScaleX = min(1f, room.width.toFloat() / max(measureText(text), 1f))
        if (hasShadow) setShadowLayer(textSize * .25f * SHADOW_SHARE, 0f, textSize * .03f, Color.argb(140, 0, 0, 0))
      }
      val middle = if (isFree) {
        CollagePoint(design.titleAt.x * Collage.PAGE_WIDTH, design.titleAt.y * page.height)
      } else {
        CollagePoint(room.x + room.width / 2, room.y + room.height / 2)
      }
      return CollageTitle(text, paint, middle, hasShadow)
    }

    /** A blur here, in parts of a browser's. */
    private const val SHADOW_SHARE = 13f / 16
  }
}
