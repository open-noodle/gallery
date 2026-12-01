package de.opennoodle.gallery.app.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import de.opennoodle.gallery.core.http.NetworkState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest

class AndroidNetworkState(context: Context) : NetworkState {
  private val manager = context.getSystemService(ConnectivityManager::class.java)
  private val emitted = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  override val changes: Flow<Unit> = emitted

  @Volatile private var network: Network? = manager.activeNetwork
  @Volatile private var known: String? = fingerprint()

  init {
    manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(available: Network) {
        if (available != network) {
          network = available
          known = fingerprint()
          emitted.tryEmit(Unit)
        }
      }

      override fun onLinkPropertiesChanged(of: Network, properties: LinkProperties) {
        val now = fingerprint()
        if (now != known) {
          known = now
          emitted.tryEmit(Unit)
        }
      }

      override fun onLost(lost: Network) {
        if (lost != network) return
        network = null
        known = null
        emitted.tryEmit(Unit)
      }
    })
  }

  override fun isConnected() = network != null

  /**
   * Asked anew each time: the sockets are on the new network before a callback says so. Kind of network, gateways (a
   * router's IPv6 link-local address is its own), DHCP server, subnet, private name servers and search domains, none of
   * which needs the location permission. Two IPv4-only networks with the same router defaults look alike; then an address
   * verified on one counts on the other. Addresses a provider changes daily are left out.
   */
  override fun fingerprint(): String? {
    val network = manager.activeNetwork ?: return null
    val link = manager.getLinkProperties(network) ?: return null
    val kinds = manager.getNetworkCapabilities(network)
    val parts = buildList {
      link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway }.filter(::isStable).forEach { add("gw ${it.hostAddress}") }
      link.dnsServers.filter(::isStable).forEach { add("dns ${it.hostAddress}") }
      link.linkAddresses.filter { it.address is Inet4Address }.forEach { add("net ${subnet(it)}") }
      link.dhcpServerAddress?.let { add("dhcp ${it.hostAddress}") }
      link.domains?.let { add("domains $it") }
      for (kind in listOf(TRANSPORT_WIFI, TRANSPORT_CELLULAR, TRANSPORT_ETHERNET, TRANSPORT_VPN)) {
        if (kinds?.hasTransport(kind) == true) add("kind $kind")
      }
    }
    // Nothing but the kind of network tells no two apart.
    if (parts.none { !it.startsWith("kind") }) return null
    return MessageDigest.getInstance("SHA-256").digest(parts.sorted().joinToString("|").encodeToByteArray())
      .take(16).joinToString("") { "%02x".format(it) }
  }

  private fun isStable(address: InetAddress) =
    address is Inet4Address || address.isLinkLocalAddress || (address.address[0].toInt() and 0xfe) == 0xfc

  private fun subnet(link: LinkAddress): String {
    val bits = link.address.address.fold(0L) { all, byte -> (all shl 8) or (byte.toLong() and 0xff) }
    val mask = (0xffffffffL shl (32 - link.prefixLength)) and 0xffffffffL
    return "${bits and mask}/${link.prefixLength}"
  }
}
