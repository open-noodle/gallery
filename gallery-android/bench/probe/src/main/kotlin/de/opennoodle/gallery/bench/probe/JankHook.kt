package de.opennoodle.gallery.bench.probe

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.metrics.performance.JankStats
import androidx.metrics.performance.PerformanceMetricsState
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** Frames of one visit to an activity. Called from the thread that renders. */
class JankSummary {
  private var frames = 0
  private var janky = 0
  private var worstNanos = 0L
  private val byState = HashMap<String, Int>()

  @Synchronized
  fun add(isJank: Boolean, nanos: Long, states: List<String>) {
    frames++
    if (!isJank) return
    janky++
    worstNanos = maxOf(worstNanos, nanos)
    for (s in states) byState.merge(s, 1, Int::plus)
  }

  /** Null when nothing was drawn. */
  @Synchronized
  fun text(): String? = if (frames == 0) null else {
    val where = byState.entries.sortedWith(compareBy({ -it.value }, { it.key })).joinToString { "${it.key} ${it.value}" }
    "%d of %d frames, worst %d ms%s".format(Locale.ROOT, janky, frames, worstNanos / 1_000_000, if (where.isEmpty()) "" else ": $where")
  }
}

/**
 * JankStats for the person holding the device: one line in the system log (tag [TAG]) per visit to an activity. Nothing is
 * stored or sent. Installs itself with this module, which no release contains. Screens name what they are doing with
 * `PerformanceMetricsState`, and the line says which of those janked.
 */
class JankHook : ContentProvider() {
  override fun onCreate(): Boolean {
    (context?.applicationContext as? Application)?.registerActivityLifecycleCallbacks(Watcher())
    return true
  }

  private class Watcher : Application.ActivityLifecycleCallbacks {
    private class Tracked(val stats: JankStats, val summary: AtomicReference<JankSummary>)

    private val tracked = HashMap<Activity, Tracked>()

    override fun onActivityResumed(activity: Activity) {
      val t = tracked.getOrPut(activity) {
        val summary = AtomicReference(JankSummary())
        val stats = JankStats.createAndTrack(activity.window) { frame ->
          summary.get().add(frame.isJank, frame.frameDurationUiNanos, frame.states.map { "${it.key}=${it.value}" })
        }
        PerformanceMetricsState.getHolderForHierarchy(activity.window.decorView).state
          ?.putState("activity", activity.javaClass.simpleName)
        Tracked(stats, summary)
      }
      t.stats.isTrackingEnabled = true
    }

    override fun onActivityPaused(activity: Activity) {
      val t = tracked[activity] ?: return
      t.stats.isTrackingEnabled = false
      t.summary.getAndSet(JankSummary()).text()?.let { Log.i(TAG, "${activity.javaClass.simpleName}: $it") }
    }

    override fun onActivityDestroyed(activity: Activity) {
      tracked.remove(activity)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
  }

  override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
  override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0

  private companion object {
    const val TAG = "gallery-jank"
  }
}
