package de.opennoodle.gallery.core.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.MediaStore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

class AndroidMediaEvents(private val context: Context) {
  /** Something changed in the media store, about the volumes, or the time zone. Watches while it is collected. */
  val changes: Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        trySend(Unit)
      }
    }
    val volumes = object : StorageManager.StorageVolumeCallback() {
      override fun onStateChanged(volume: StorageVolume) {
        trySend(Unit)
      }
    }
    val zone = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        trySend(Unit)
      }
    }
    val storage = context.getSystemService(StorageManager::class.java)
    context.contentResolver.registerContentObserver(MediaStore.AUTHORITY_URI, true, observer)
    storage.registerStorageVolumeCallback(context.mainExecutor, volumes)
    context.registerReceiver(zone, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED))
    awaitClose {
      context.contentResolver.unregisterContentObserver(observer)
      storage.unregisterStorageVolumeCallback(volumes)
      context.unregisterReceiver(zone)
    }
  }.conflate()

  private val screen = MutableStateFlow(context.getSystemService(PowerManager::class.java).isInteractive)

  /** Watches for as long as the process lives. */
  val screenOn: StateFlow<Boolean> = screen

  init {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        screen.value = intent.action == Intent.ACTION_SCREEN_ON
      }
    }
    context.registerReceiver(
      receiver,
      IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) },
    )
  }
}
