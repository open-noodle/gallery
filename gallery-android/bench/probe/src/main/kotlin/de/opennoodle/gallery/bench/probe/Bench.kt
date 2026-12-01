package de.opennoodle.gallery.bench.probe

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Runs a screen's scenes in its own activity and reports to the system log under [TAG], where `tools/bench.py` reads them.
 *
 * Intent extras: `run` names the run, `only` limits it to scenes with that text in their name.
 */
// The back dispatcher offers its events to tests, which a benchmark is.
@SuppressLint("VisibleForTests")
object Bench {
  const val TAG = "gallery-bench"

  /** [subject] is the view the gestures land on. */
  fun start(activity: ComponentActivity, subject: View, provider: SceneProvider, meter: DrawMeter?) {
    val report = Report(activity.intent.getStringExtra("run") ?: "by-hand") { Log.i(TAG, it) }
    val scope = CoroutineScope(Dispatchers.Main)
    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val runner = Runner(
      provider = provider,
      gestures = gestures(activity, subject),
      gauge = WindowGauge(activity.window, meter),
      report = report,
      clockMs = SystemClock::uptimeMillis,
      rest = { delay(it) },
      only = activity.intent.getStringExtra("only").orEmpty(),
      facts = facts(activity),
    )
    val guard = Guard(activity, runner::interrupted)
    activity.lifecycle.addObserver(object : LifecycleEventObserver {
      override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_PAUSE) guard.notice("the activity was paused")
        if (event == Lifecycle.Event.ON_DESTROY) scope.cancel()
      }
    })
    scope.launch {
      while (!activity.hasWindowFocus() && !guard.locked) delay(100)
      guard.watch()
      runner.run()
      guard.stop()
    }
  }

  private fun facts(activity: ComponentActivity): Map<String, String> {
    val config = activity.resources.configuration
    val display = activity.display
    val bounds = activity.windowManager.currentWindowMetrics.bounds
    return mapOf(
      "class" to if (config.smallestScreenWidthDp >= 600) "tablet" else "phone",
      "window" to "${bounds.width()}x${bounds.height()}",
      "density" to config.densityDpi.toString(),
      "hz" to (display?.supportedModes?.maxOf { it.refreshRate } ?: 0f).toInt().toString(),
      "debuggable" to (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0).toString(),
    )
  }

  private val frames = object : FrameClock {
    override val now get() = SystemClock.uptimeMillis()
    override suspend fun frame(): Long = suspendCancellableCoroutine { c ->
      val callback = Choreographer.FrameCallback { c.resume(SystemClock.uptimeMillis()) }
      Choreographer.getInstance().postFrameCallback(callback)
      c.invokeOnCancellation { Choreographer.getInstance().removeFrameCallback(callback) }
    }
  }

  private fun gestures(activity: ComponentActivity, subject: View): Gestures {
    val at = IntArray(2)
    val touches = Touches(activity)
    val back = activity.onBackPressedDispatcher
    return Gestures(
      area = {
        subject.getLocationInWindow(at)
        Area(at[0].toFloat(), at[1].toFloat(), subject.width.toFloat(), subject.height.toFloat())
      },
      density = activity.resources.displayMetrics.density,
      longPressMs = ViewConfiguration.getLongPressTimeout().toLong(),
      clock = frames,
      rest = { delay(it) },
      touch = touches::send,
      back = {
        when (it) {
          is Back.Started -> {
            check(back.hasEnabledCallbacks()) { "nothing on this screen handles back" }
            back.dispatchOnBackStarted(event(it.at, 0f))
          }
          is Back.Progressed -> back.dispatchOnBackProgressed(event(it.at, it.progress))
          Back.Committed -> back.onBackPressed()
          Back.Cancelled -> back.dispatchOnBackCancelled()
        }
      },
    )
  }

  private fun event(at: Point, progress: Float) = BackEventCompat(at.x, at.y, progress, BackEventCompat.EDGE_LEFT)
}

private class Touches(private val activity: ComponentActivity) {
  private var downAt = 0L

  fun send(touch: Touch) {
    val now = SystemClock.uptimeMillis()
    if (touch.action == TouchAction.Down) downAt = now
    val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    val action = when (touch.action) {
      TouchAction.Down -> MotionEvent.ACTION_DOWN
      TouchAction.Move -> MotionEvent.ACTION_MOVE
      TouchAction.PointerDown -> MotionEvent.ACTION_POINTER_DOWN or second
      TouchAction.PointerUp -> MotionEvent.ACTION_POINTER_UP or second
      TouchAction.Up -> MotionEvent.ACTION_UP
      TouchAction.Cancel -> MotionEvent.ACTION_CANCEL
    }
    val properties = Array(touch.points.size) {
      MotionEvent.PointerProperties().apply {
        id = it
        toolType = MotionEvent.TOOL_TYPE_FINGER
      }
    }
    val coords = Array(touch.points.size) {
      MotionEvent.PointerCoords().apply {
        x = touch.points[it].x
        y = touch.points[it].y
        pressure = 1f
        size = 1f
      }
    }
    val event = MotionEvent.obtain(
      downAt, now, action, touch.points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
    )
    activity.dispatchTouchEvent(event)
    event.recycle()
  }
}

/** Notices what makes a run worthless: a locked screen, a lost window, a person touching the device. */
private class Guard(private val activity: ComponentActivity, private val report: (String) -> Unit) {
  private var watching = false
  private val seen = HashSet<String>()
  val locked get() = activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked

  fun watch() {
    watching = true
    if (locked) notice("the screen is locked")
    val real = activity.window.callback
    activity.window.callback = object : Window.Callback by real {
      // The harness calls the activity directly, so a touch that comes this way is a finger.
      override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        notice("a person touched the screen")
        return real.dispatchTouchEvent(event)
      }

      override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        notice("a key was pressed")
        return real.dispatchKeyEvent(event)
      }

      override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) notice("the window lost focus")
        real.onWindowFocusChanged(hasFocus)
      }

      override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        real.onProvideKeyboardShortcuts(data, menu, deviceId)

      override fun onPointerCaptureChanged(hasCapture: Boolean) = real.onPointerCaptureChanged(hasCapture)
    }
  }

  fun stop() {
    watching = false
  }

  fun notice(why: String) {
    if (watching && seen.add(why)) report(why)
  }
}
