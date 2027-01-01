package de.opennoodle.gallery.bench

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry

/** One finger that stays down: UiDevice's own gestures always let go at the end. */
class Touch {
  private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
  private var began = 0L

  fun down(x: Float, y: Float) {
    began = SystemClock.uptimeMillis()
    send(MotionEvent.ACTION_DOWN, x, y)
  }

  /** Every 10 ms, about as often as a touch screen says where a finger is. */
  fun move(x: Float, y: Float) {
    last = x to y
    send(MotionEvent.ACTION_MOVE, x, y)
    SystemClock.sleep(10)
  }

  fun up() = send(MotionEvent.ACTION_UP, last.first, last.second)

  private var last = 0f to 0f

  private fun send(action: Int, x: Float, y: Float) {
    last = x to y
    val event = MotionEvent.obtain(began, SystemClock.uptimeMillis(), action, x, y, 0)
    event.source = InputDevice.SOURCE_TOUCHSCREEN
    check(automation.injectInputEvent(event, false)) { "the touch at $x, $y was refused" }
    event.recycle()
  }
}
