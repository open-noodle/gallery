package de.opennoodle.gallery.app.background

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import de.opennoodle.gallery.app.GalleryApp
import de.opennoodle.gallery.core.backup.RunKind
import kotlinx.coroutines.launch

/**
 * "Back up now" on Android 11 to 13, which have no transfer jobs. Started only while the app is visible, by the user. Later
 * versions do not have it at all (see the manifest).
 */
class BackupService : Service() {
  private val graph by lazy { (application as GalleryApp).graph }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    try {
      startForeground(BackupNotifications.PROGRESS, graph.notifications.progress(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } catch (e: RuntimeException) {
      graph.problem("the service", e)
      stopSelf()
      return START_NOT_STICKY
    }
    graph.scope.launch {
      try {
        graph.core.await().background.started(RunKind.Service) {
          stopForeground(STOP_FOREGROUND_REMOVE)
          stopSelf()
        }
      } catch (e: Exception) {
        graph.problem("the service", e)
        stopSelf()
      }
    }
    // After a death the jobs go on: it could not be started unseen again.
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    graph.coreNow()?.background?.stopped(RunKind.Service, null)
    super.onDestroy()
  }
}
