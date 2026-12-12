package de.opennoodle.gallery.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZoneId

/** The zone the phone is in. */
class DeviceZone(context: Context) {
  private val current = MutableStateFlow(ZoneId.systemDefault())
  val state: StateFlow<ZoneId> = current.asStateFlow()

  init {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        current.value = ZoneId.systemDefault()
      }
    }
    ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
  }
}
