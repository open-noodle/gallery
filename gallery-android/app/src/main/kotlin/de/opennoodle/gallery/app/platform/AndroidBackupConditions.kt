package de.opennoodle.gallery.app.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED
import android.os.BatteryManager
import android.os.Build
import de.opennoodle.gallery.app.background.AndroidHealth
import de.opennoodle.gallery.core.backup.BackupConditions
import de.opennoodle.gallery.core.backup.NetworkKind
import de.opennoodle.gallery.core.backup.needsLocalNetworkPermission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Watches for as long as the process lives. */
class AndroidBackupConditions(private val context: Context, override val foreground: StateFlow<Boolean>) : BackupConditions {
  private val manager = context.getSystemService(ConnectivityManager::class.java)
  private val kind = MutableStateFlow(kindOf(manager.activeNetwork?.let(manager::getNetworkCapabilities)))

  /** Whether it costs, whatever it is: "Wi-Fi" in the settings means unmetered. Whether it reaches the server is asked elsewhere. */
  override val network: StateFlow<NetworkKind> = kind

  private val low = MutableStateFlow(
    context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true,
  )
  override val batteryLow: StateFlow<Boolean> = low

  private val plugged = MutableStateFlow(context.getSystemService(BatteryManager::class.java).isCharging)
  override val charging: StateFlow<Boolean> = plugged

  private val local = MutableStateFlow(true)
  override val localNetworkAllowed: StateFlow<Boolean> = local
  @Volatile private var serverIsLocal = false

  /** Also when the permission may have changed, which nobody announces. */
  fun checkLocalNetwork(serverIsLocal: Boolean = this.serverIsLocal) {
    this.serverIsLocal = serverIsLocal
    val needed = needsLocalNetworkPermission(Build.VERSION.SDK_INT, context.applicationInfo.targetSdkVersion, serverIsLocal)
    local.value = !needed || context.checkSelfPermission(AndroidHealth.LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
  }

  /** Data saver or sleep: the network is there, and not for us. */
  @Volatile private var blocked = false
  @Volatile private var capabilities: NetworkCapabilities? = null

  init {
    manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
      override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        this@AndroidBackupConditions.capabilities = capabilities
        kind.value = if (blocked) NetworkKind.None else kindOf(capabilities)
      }

      override fun onBlockedStatusChanged(network: Network, isBlocked: Boolean) {
        blocked = isBlocked
        kind.value = if (blocked) NetworkKind.None else kindOf(capabilities)
      }

      override fun onLost(network: Network) {
        capabilities = null
        kind.value = NetworkKind.None
      }
    })
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
          Intent.ACTION_BATTERY_LOW -> low.value = true
          Intent.ACTION_BATTERY_OKAY -> low.value = false
          BatteryManager.ACTION_CHARGING -> plugged.value = true
          BatteryManager.ACTION_DISCHARGING -> plugged.value = false
        }
      }
    }
    val actions = IntentFilter()
    for (action in listOf(Intent.ACTION_BATTERY_LOW, Intent.ACTION_BATTERY_OKAY, BatteryManager.ACTION_CHARGING, BatteryManager.ACTION_DISCHARGING)) actions.addAction(action)
    context.registerReceiver(receiver, actions)
  }

  private fun kindOf(capabilities: NetworkCapabilities?) = when {
    capabilities == null -> NetworkKind.None
    capabilities.hasCapability(NET_CAPABILITY_NOT_METERED) -> NetworkKind.Unmetered
    else -> NetworkKind.Metered
  }
}
