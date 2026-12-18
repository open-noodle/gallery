package de.opennoodle.gallery.app.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.opennoodle.gallery.app.GalleryApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The phone was started, the app was updated, the clock was set, an alarm of ours, or a button of our notification. */
class BackupReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.action ?: return
    val graph = (context.applicationContext as GalleryApp).graph
    val pending = goAsync()
    graph.scope.launch {
      try {
        withTimeoutOrNull(LIMIT) {
          val background = graph.core.await().background
          when (action) {
            STALE -> background.alarm()
            PAUSE -> background.pause(System.currentTimeMillis() + PAUSE_MILLIS)
            RESUME -> background.pause(null)
            else -> background.wokenUp()
          }
        }
      } catch (e: Exception) {
        graph.problem("woken up", e)
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val STALE = "de.opennoodle.gallery.STALE"
    const val PAUSE = "de.opennoodle.gallery.PAUSE"
    const val RESUME = "de.opennoodle.gallery.RESUME"

    /** A pause that had to be ended by hand would be forgotten. */
    const val PAUSE_MILLIS = 3_600_000L

    /** Android allows ten seconds. */
    private const val LIMIT = 9_000L
  }
}
