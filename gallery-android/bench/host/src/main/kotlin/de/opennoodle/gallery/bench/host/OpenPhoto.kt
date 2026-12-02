package de.opennoodle.gallery.bench.host

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.timeline.PhotoPlaces

/** A photo that flies out of its cell and back, until slice 15 has the viewer. */
@SuppressLint("ViewConstructor")
class OpenPhoto(context: Context, private val places: PhotoPlaces, private val picture: (RowKey) -> Bitmap) : View(context) {
  private var row: RowKey? = null
  private var bitmap: Bitmap? = null
  private val from = RectF()
  private val flight = FrameSpring(Spring.Flight)
  private var pulled = 0f
  private var lastFrame = 0L
  private val fill = Paint()
  private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
  private val rect = RectF()

  val back = object : OnBackPressedCallback(false) {
    override fun handleOnBackStarted(backEvent: BackEventCompat) = handleOnBackProgressed(backEvent)

    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
      pulled = backEvent.progress
      nextFrame()
    }

    override fun handleOnBackCancelled() {
      pulled = 0f
      nextFrame()
    }

    override fun handleOnBackPressed() {
      isEnabled = false
      flight.value -= pulled * .3f
      pulled = 0f
      flight.target = 0f
      nextFrame()
    }
  }

  fun open(row: RowKey) {
    from.set(places.rectOf(row) ?: return)
    this.row = row
    bitmap = picture(row)
    places.hidden = row
    flight.snap(0f)
    flight.target = 1f
    back.isEnabled = true
    lastFrame = 0
    nextFrame()
  }

  /** A test's own. */
  internal var nextFrame: () -> Unit = { postInvalidateOnAnimation() }
  internal var clock: () -> Long = { drawingTime }

  override fun onDraw(canvas: Canvas) {
    val bitmap = bitmap ?: return
    val now = clock()
    val more = flight.step(if (lastFrame == 0L) 0f else (now - lastFrame) / 1000f)
    lastFrame = now
    // Before anything is drawn: what is drawn last stays until the view is drawn again, and nothing asks for that.
    if (!more && flight.target == 0f) return landed()
    val f = flight.value - pulled * .3f
    fill.color = Color.BLACK
    fill.alpha = (255 * f.coerceIn(0f, 1f)).toInt()
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
    val side = width.toFloat()
    val top = (height - side) / 2
    fun mix(a: Float, b: Float) = a + (b - a) * f
    rect.set(mix(from.left, 0f), mix(from.top, top), mix(from.right, side), mix(from.bottom, top + side))
    canvas.drawBitmap(bitmap, null, rect, smooth)
    // The cell under it is drawn again for the frame in which it goes.
    if (flight.value == 0f && flight.target == 0f) places.hidden = null
    if (more) nextFrame()
  }

  private fun landed() {
    bitmap = null
    row = null
  }
}
