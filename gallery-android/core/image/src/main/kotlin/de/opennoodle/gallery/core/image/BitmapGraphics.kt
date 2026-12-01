package de.opennoodle.gallery.core.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import java.nio.ByteBuffer
import kotlin.math.min

/** Pages and tiles as Android's bitmaps. */
object BitmapGraphics : PageGraphics<Bitmap> {
  private class Tools {
    val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    val flat = Paint()
    val from = Rect()
    val to = RectF()
  }

  private val tools = object : ThreadLocal<Tools>() {
    override fun initialValue() = Tools()
  }

  override fun canvas(width: Int, height: Int): PageCanvas<Bitmap> = BitmapCanvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))

  override fun canvas(width: Int, height: Int, background: Int): PageCanvas<Bitmap> {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    if (background ushr 24 == 0xff) {
      bitmap.eraseColor(background)
      bitmap.setHasAlpha(false)
    }
    return BitmapCanvas(bitmap)
  }

  override fun tiny(colors: IntArray, cols: Int, rows: Int): Bitmap = Bitmap.createBitmap(colors, cols, rows, Bitmap.Config.ARGB_8888)

  override fun square(picture: Bitmap, side: Int): Bitmap {
    val size = min(side, min(picture.width, picture.height))
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
    draw(Canvas(out), picture, 0f, 0f, size.toFloat())
    return out
  }

  // One at a time: the driver makes the screen's own thread wait behind all who give it pictures.
  private val uploading = Any()

  // Pages are large, and where everything is at hand a screen of them is ready at once: a frame or two lies between them.
  private val between = Any()
  private const val BETWEEN_MS = 12L

  override fun toScreen(picture: Bitmap): Bitmap {
    val screen = synchronized(uploading) { picture.copy(Bitmap.Config.HARDWARE, false) } ?: return picture
    picture.recycle()
    return screen
  }

  override fun shorterSide(picture: Bitmap) = min(picture.width, picture.height)

  override fun bytes(picture: Bitmap): Long =
    if (picture.config == Bitmap.Config.HARDWARE) picture.width * picture.height * 4L else picture.allocationByteCount.toLong()

  override fun recycle(picture: Bitmap) = picture.recycle()

  override fun pack(square: Bitmap): ByteArray? {
    if (square.config != Bitmap.Config.RGB_565 || square.width != Squares.SIDE || square.height != Squares.SIDE) return null
    return ByteArray(Squares.BYTES).also { square.copyPixelsToBuffer(ByteBuffer.wrap(it)) }
  }

  override fun unpack(pixels: ByteArray): Bitmap =
    Bitmap.createBitmap(Squares.SIDE, Squares.SIDE, Bitmap.Config.RGB_565).apply { copyPixelsFromBuffer(ByteBuffer.wrap(pixels)) }

  fun hash(pixels: HashPixels): Bitmap = Bitmap.createBitmap(pixels.argb, pixels.width, pixels.height, Bitmap.Config.ARGB_8888)

  /** The middle of [picture], as large as the cell. */
  private fun draw(canvas: Canvas, picture: Bitmap, left: Float, top: Float, side: Float) {
    val tools = tools.get()!!
    val shorter = min(picture.width, picture.height)
    val x = (picture.width - shorter) / 2
    val y = (picture.height - shorter) / 2
    tools.from.set(x, y, x + shorter, y + shorter)
    tools.to.set(left, top, left + side, top + side)
    canvas.drawBitmap(picture, tools.from, tools.to, tools.smooth)
  }

  private class BitmapCanvas(private val bitmap: Bitmap) : PageCanvas<Bitmap> {
    // A Canvas of its own per call: several threads draw different cells at once.
    override fun photo(left: Float, top: Float, side: Float, picture: Bitmap) = draw(Canvas(bitmap), picture, left, top, side)

    override fun fill(left: Float, top: Float, side: Float, argb: Int) {
      val flat = tools.get()!!.flat
      flat.color = argb
      Canvas(bitmap).drawRect(left, top, left + side, top + side, flat)
    }

    override fun hash(left: Float, top: Float, side: Float, pixels: HashPixels) {
      val blur = BitmapGraphics.hash(pixels)
      draw(Canvas(bitmap), blur, left, top, side)
      blur.recycle()
    }

    override fun snapshot(): Bitmap? = synchronized(between) {
      synchronized(uploading) { bitmap.copy(Bitmap.Config.HARDWARE, false) }.also { SystemClock.sleep(BETWEEN_MS) }
    }

    override fun recycle() = bitmap.recycle()
  }
}
