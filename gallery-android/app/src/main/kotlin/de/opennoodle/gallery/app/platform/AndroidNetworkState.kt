package de.opennoodle.gallery.app.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import de.opennoodle.gallery.core.http.NetworkState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.security.MessageDigest

class AndroidNetworkState(context: Context) : NetworkState {
  private val manager = context.getSystemService(ConnectivityManager::class.java)
  private val emitted = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  override val changes: Flow<Unit> = emitted

  @Volatile private var network: Network? = null
  @Volatile private var link: LinkProperties? = null

  init {
    manager.activeNetwork?.let {
      network = it
      link = manager.getLinkProperties(it)
    }
    manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(available: Network) {
        if (available != network) {
          network = available
          link = null
          emitted.tryEmit(Unit)
        }
      }

      override fun onLinkPropertiesChanged(of: Network, properties: LinkProperties) {
        val before = fingerprint()
        link = properties
        if (fingerprint() != before) emitted.tryEmit(Unit)
      }

      override fun onLost(lost: Network) {
        if (lost != network) return
        network = null
        link = null
        emitted.tryEmit(Unit)
      }
    })
  }

  override fun isConnected() = network != null

  /**
   * Gateways, name servers and search domains. Two homes may share them all; then a 401 of the other home's server would
   * count, if it also ran this app's server at the same address.
   */
  override fun fingerprint(): String? {
    val link = link ?: network?.let(manager::getLinkProperties) ?: return null
    val parts = link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway?.hostAddress } +
      link.dnsServers.mapNotNull { it.hostAddress } + link.domains.orEmpty()
    val isVpn = network?.let(manager::getNetworkCapabilities)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    val text = (parts.sorted() + "vpn=$isVpn").joinToString("|")
    return MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).take(8).joinToString("") { "%02x".format(it) }
  }
}
