package de.opennoodle.gallery.app.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import de.opennoodle.gallery.core.api.WifiName
import de.opennoodle.gallery.feature.settings.WifiAccess
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The name of the Wi-Fi, which Android counts as the precise location: nothing is asked without the permission. */
class AndroidWifi(private val context: Context) : WifiName {
  fun access() = WifiAccess(
    inFront = has(Manifest.permission.ACCESS_FINE_LOCATION),
    always = has(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
    locationOn = context.getSystemService(LocationManager::class.java).isLocationEnabled,
  )

  private fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  override suspend fun read(): String? {
    if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) return null
    val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) withTimeoutOrNull(PATIENCE) { ask() } else old()
    return nameOf(raw)
  }

  /** Whoever wants the name has to say so when asking, and is told a moment later. */
  @RequiresApi(Build.VERSION_CODES.S)
  private suspend fun ask(): String? = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
      override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        trySend((capabilities.transportInfo as? WifiInfo)?.ssid)
      }
    }
    manager.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
  }.first()

  @Suppress("DEPRECATION") // What replaced it came with Android 12.
  private fun old(): String? = context.getSystemService(WifiManager::class.java).connectionInfo?.ssid

  companion object {
    private const val PATIENCE = 1_000L

    /** As Android writes it: in quotes, or a number where it is no text. Null for "not told". */
    fun nameOf(raw: String?): String? = raw?.takeIf { it != UNKNOWN }?.let { if (it.length >= 2 && it.startsWith('"') && it.endsWith('"')) it.drop(1).dropLast(1) else it }?.ifEmpty { null }

    private const val UNKNOWN = "<unknown ssid>"
  }
}
