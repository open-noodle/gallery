package de.opennoodle.gallery.app.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkRequest
import de.opennoodle.gallery.core.http.NetworkState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.net.InetAddress

class AndroidNetworkState(context: Context) : NetworkState {
  private val manager = context.getSystemService(ConnectivityManager::class.java)
  private val emitted = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  override val changes: Flow<Unit> = emitted

  @Volatile private var network: Network? = manager.activeNetwork
  @Volatile private var known: String? = fingerprint()

  init {
    // What lies below a VPN changes without the VPN changing.
    val real = NetworkRequest.Builder().addCapability(NET_CAPABILITY_INTERNET).build()
    manager.registerNetworkCallback(real, object : ConnectivityManager.NetworkCallback() {
      override fun onLinkPropertiesChanged(of: Network, properties: LinkProperties) = look()
      override fun onLost(lost: Network) = look()
    })
    manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(available: Network) {
        if (available != network) {
          network = available
          known = fingerprint()
          emitted.tryEmit(Unit)
        }
      }

      override fun onLinkPropertiesChanged(of: Network, properties: LinkProperties) = look()

      override fun onLost(lost: Network) {
        if (lost != network) return
        network = null
        known = null
        emitted.tryEmit(Unit)
      }
    })
  }

  private fun look() {
    val now = fingerprint()
    if (now != known) {
      known = now
      emitted.tryEmit(Unit)
    }
  }

  override fun isConnected() = network != null

  /** Asked anew each time: the sockets are on the new network before a callback says so. */
  override fun fingerprint(): String? {
    val active = manager.activeNetwork ?: return null
    val facts = facts(active) ?: return null
    return NetworkFacts.fingerprint(facts, if (facts.isVpn) below() else emptyList())
  }

  override fun isOnLink(address: InetAddress): Boolean {
    val facts = manager.activeNetwork?.let(::facts) ?: return false
    return (if (facts.isVpn) below() + facts else listOf(facts)).any { it.hasOnLink(address) }
  }

  /** Where a VPN runs over. */
  private fun below(): List<NetworkFacts> {
    @Suppress("DEPRECATION") // Its replacement is a callback, which comes too late.
    val all = manager.allNetworks
    return all.filter { manager.getNetworkCapabilities(it)?.hasCapability(NET_CAPABILITY_INTERNET) == true }.mapNotNull(::facts)
  }

  private fun facts(network: Network): NetworkFacts? {
    val link = manager.getLinkProperties(network) ?: return null
    val has = manager.getNetworkCapabilities(network) ?: return null
    return NetworkFacts(
      kinds = NetworkFacts.Kind.entries.filter { has.hasTransport(it.transport) }.toSet(),
      gateways = link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway },
      nameServers = link.dnsServers,
      addresses = link.linkAddresses.map { it.address to it.prefixLength },
      dhcpServer = link.dhcpServerAddress,
      domains = link.domains,
    )
  }
}
