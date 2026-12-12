package de.opennoodle.gallery.feature.locked

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.WeakHashMap

/**
 * While this is composed the window is in no screenshot, recording, cast or recents picture, nor are its dialogs, which inherit it.
 * It stays so until something else has been drawn on a screen somebody sees: what the window last showed would be pictured else.
 */
@Composable
fun SecureWindow() {
  val activity = LocalActivity.current ?: return
  DisposableEffect(activity) {
    val window = SecureWindows.of(activity)
    window.hold()
    onDispose { window.release() }
  }
}

internal class SecureWindows private constructor(private val activity: Activity) {
  private var holders = 0

  fun hold() {
    if (holders++ > 0) return
    activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(false)
  }

  fun release() {
    if (--holders == 0) clearOnceDrawn()
  }

  private fun clearOnceDrawn() {
    val lifecycle = (activity as? ComponentActivity)?.lifecycle ?: return
    if (lifecycle.currentState == Lifecycle.State.DESTROYED) return
    if (lifecycle.currentState != Lifecycle.State.RESUMED) {
      lifecycle.addObserver(object : LifecycleEventObserver {
        override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: Lifecycle.Event) {
          if (event != Lifecycle.Event.ON_RESUME) return
          lifecycle.removeObserver(this)
          if (holders == 0) clearOnceDrawn()
        }
      })
      return
    }
    // Two frames: the one that is being made, and the one after it, which is of something else.
    val view = activity.window.decorView
    view.postOnAnimation {
      view.postOnAnimation {
        if (holders > 0) return@postOnAnimation
        if (lifecycle.currentState != Lifecycle.State.RESUMED) return@postOnAnimation clearOnceDrawn()
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(true)
      }
    }
  }

  companion object {
    private val known = WeakHashMap<Activity, SecureWindows>()

    fun of(activity: Activity): SecureWindows = known.getOrPut(activity) { SecureWindows(activity) }
  }
}
