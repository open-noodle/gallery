package de.opennoodle.gallery.app.platform

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** True while a screen of the app is visible. */
class AppForeground(app: Application) {
  private var started = 0
  private val current = MutableStateFlow(false)
  val state: StateFlow<Boolean> = current.asStateFlow()
  private val resumed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** A screen is in front again: the app was away, or a dialog of the system was before it. */
  val resumes: Flow<Unit> = resumed

  init {
    app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
      override fun onActivityStarted(activity: Activity) {
        current.value = ++started > 0
      }

      override fun onActivityStopped(activity: Activity) {
        // A rotation stops one and starts the next; that is not the background.
        if (--started == 0 && !activity.isChangingConfigurations) current.value = false
      }

      override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
      override fun onActivityResumed(activity: Activity) {
        resumed.tryEmit(Unit)
      }

      override fun onActivityPaused(activity: Activity) = Unit
      override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
      override fun onActivityDestroyed(activity: Activity) = Unit
    })
  }
}
