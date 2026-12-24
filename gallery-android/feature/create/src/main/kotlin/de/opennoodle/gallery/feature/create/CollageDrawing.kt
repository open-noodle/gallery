package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageDesign
import de.opennoodle.gallery.core.model.create.CollageFrame
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CollageView
import de.opennoodle.gallery.core.model.create.CreatePhoto
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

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

  /** Without a [picture], a gray place. */
  fun photo(canvas: Canvas, index: Int, picture: Bitmap?, view: CollageView) {
    val frame = frames[index]
    inFrame(canvas, frame) { box ->
      val shape = Path()
      if (frame.isRound) {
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
    }
  }

  fun end(canvas: Canvas) {
    if (!design.page.hasTitle) return
    val box = design.page.titleBox
    val text = design.title.trim()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
      typeface = Typeface.DEFAULT_BOLD
      color = opaque(if (isDark(design.background)) 0xFFFFFF else 0x18191C)
      textAlign = Paint.Align.CENTER
      textSize = 60f
    }
    while (paint.textSize > 18 && paint.measureText(text) > box.width) paint.textSize -= 2
    // One that is still too long is pressed together, as a browser does.
    paint.textScaleX = min(1f, box.width.toFloat() / max(paint.measureText(text), 1f))
    canvas.save()
    canvas.scale(scale, scale)
    val middle = (box.y + box.height / 2).toFloat() - (paint.ascent() + paint.descent()) / 2
    canvas.drawText(text, (box.x + box.width / 2).toFloat(), middle, paint)
    canvas.restore()
  }

  /** With the origin at the middle of a frame, turned with it, in units of the page. */
  private inline fun inFrame(canvas: Canvas, frame: CollageFrame, draw: (RectF) -> Unit) {
    val box = frame.box
    canvas.save()
    canvas.scale(scale, scale)
    canvas.translate((box.x + box.width / 2).toFloat(), (box.y + box.height / 2).toFloat())
    canvas.rotate(frame.turn.toFloat())
    draw(RectF((-box.width / 2).toFloat(), (-box.height / 2).toFloat(), (box.width / 2).toFloat(), (box.height / 2).toFloat()))
    canvas.restore()
  }

  companion object {
    /** Pixels of the saved photo's longer side: sharp in print. */
    private const val SAVED_SIDE = 3200.0
    private const val QUALITY = 92

    /** As soft as a canvas' blur of 16 in a browser. */
    private const val SHADOW = 13f
    private const val SHADOW_DOWN = 5.0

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
    suspend fun jpeg(maker: CollageMaker, picture: suspend (CreatePhoto, Int) -> Bitmap): ByteArray {
      val page = draw(maker, picture)
      try {
        val file = ByteArrayOutputStream()
        check(page.compress(Bitmap.CompressFormat.JPEG, QUALITY, file))
        return file.toByteArray()
      } finally {
        page.recycle()
      }
    }

    internal suspend fun draw(maker: CollageMaker, picture: suspend (CreatePhoto, Int) -> Bitmap): Bitmap {
      val width = savedWidth(maker.design.ratio)
      val frames = maker.frames
      val page = Bitmap.createBitmap(width, (width / maker.design.ratio).roundToInt(), Bitmap.Config.ARGB_8888)
      val canvas = Canvas(page)
      val drawing = CollageDrawing(maker.design, frames, width.toDouble())
      drawing.begin(canvas)
      maker.chosen.forEachIndexed { index, id ->
        currentCoroutineContext().ensureActive()
        val photo = maker.photos.first { it.id == id }
        val view = maker.viewOf(id)
        drawing.photo(canvas, index, picture(photo, side(photo, frames[index], view, width / Collage.PAGE_WIDTH)).software(), view)
      }
      drawing.end(canvas)
      return page
    }

    /** One that lies in the graphics memory cannot be drawn into a file. */
    private fun Bitmap.software(): Bitmap = if (config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) else this
  }
}
