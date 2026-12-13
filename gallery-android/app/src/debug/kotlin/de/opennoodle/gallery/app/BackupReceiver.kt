package de.opennoodle.gallery.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.backup.BackupSettings
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Backup without its screens, in the log under `GalleryBackup`:
 * `adb shell am broadcast -n de.opennoodle.gallery.preview.debug/de.opennoodle.gallery.app.BackupReceiver [--ez on true] [--ez camera true] [--ez verify true]`.
 * `on` is the switch, `camera` chooses the camera folder, `verify` checks every photo. Uploads need the app in front.
 */
class BackupReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val graph = (context.applicationContext as GalleryApp).graph
    val pending = goAsync()
    graph.scope.launch {
      try {
        val core = graph.core.await()
        val account = checkNotNull((core.sessions.state.value as? SessionState.Active)?.session?.account) { "sign in first" }
        if (intent.getBooleanExtra("camera", false)) {
          core.device.choose(account, core.device.albums(account).first().filter { it.isCamera }.associate { it.id to AlbumSelection.Selected })
        }
        if (intent.hasExtra("on")) {
          val settings: BackupSettings = core.backup.settings(account).first()
          core.backup.choose(account, settings.copy(enabled = intent.getBooleanExtra("on", false)))
        }
        if (intent.getBooleanExtra("verify", false)) Log.i(TAG, "${core.backup.verify()}")
        Log.i(TAG, "${core.backup.status()} last: ${core.backup.stopped.value}")
      } catch (e: Exception) {
        Log.e(TAG, "failed", e)
      }
      pending.finish()
    }
  }

  private companion object {
    const val TAG = "GalleryBackup"
  }
}
