package de.opennoodle.gallery.app.platform

import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest

/** What tells one network from another without the location permission. */
data class NetworkFacts(
  val kinds: Set<Kind>,
  val gateways: List<InetAddress> = emptyList(),
  val nameServers: List<InetAddress> = emptyList(),
  /** With the length of their prefix. */
  val addresses: List<Pair<InetAddress, Int>> = emptyList(),
  val dhcpServer: InetAddress? = null,
  val domains: String? = null,
) {
  enum class Kind(val transport: Int) {
    Wifi(NetworkCapabilities.TRANSPORT_WIFI),
    Cellular(NetworkCapabilities.TRANSPORT_CELLULAR),
    Ethernet(NetworkCapabilities.TRANSPORT_ETHERNET),
    Vpn(NetworkCapabilities.TRANSPORT_VPN),
  }

  val isVpn: Boolean get() = Kind.Vpn in kinds

  /** In the subnet of one of this network's own addresses. A phone network's are nobody's home. */
  fun hasOnLink(address: InetAddress): Boolean = Kind.Cellular !in kinds && addresses.any { (own, length) ->
    val (a, b) = own.address to address.address
    a.size == b.size && length in 1..a.size * 8 && (0 until length).all { i -> (a[i / 8].toInt() xor b[i / 8].toInt()) shr (7 - i % 8) and 1 == 0 }
  }

  private fun details(): List<String> = buildList {
    gateways.filter(::isStable).forEach { add("gw ${it.hostAddress}") }
    nameServers.filter(::isStable).forEach { add("dns ${it.hostAddress}") }
    addresses.forEach { (address, length) -> if (address is Inet4Address) add("net ${subnet(address, length)}") }
    dhcpServer?.let { add("dhcp ${it.hostAddress}") }
    domains?.let { add("domains $it") }
  }

  companion object {
    /**
     * The same on every visit. Kind of network, gateways (a router's IPv6 link-local address is its own), DHCP server,
     * subnet, private name servers and search domains. Under a VPN also those of the networks [below] it, because the VPN
     * may leave local addresses to them; a phone network comes and goes beside a Wi-Fi and counts only without one.
     * Addresses a provider changes daily are left out. Null when nothing but the kind is known, which tells no two apart.
     *
     * What stays equal: two IPv4-only networks with the same router defaults, so an address verified on one counts on the
     * other; and one network whose router was replaced by one with the same defaults.
     */
    fun fingerprint(active: NetworkFacts, below: List<NetworkFacts>): String? {
      val real = if (active.isVpn) below.filterNot { it.isVpn } else emptyList()
      val fixed = real.filter { Kind.Wifi in it.kinds || Kind.Ethernet in it.kinds }.ifEmpty { real }
      // A VPN that is all there is to know says nothing about the network its local addresses are on.
      if (active.isVpn && fixed.none { it.details().isNotEmpty() }) return null
      val parts = (listOf("" to active) + fixed.map { "below " to it }).flatMap { (where, facts) ->
        facts.details().map { where + it } + facts.kinds.map { "$where$it" }
      }
      if (active.details().isEmpty() && !active.isVpn) return null
      return MessageDigest.getInstance("SHA-256").digest(parts.sorted().joinToString("|").encodeToByteArray())
        .take(16).joinToString("") { "%02x".format(it) }
    }

    private fun isStable(address: InetAddress) =
      address is Inet4Address || address.isLinkLocalAddress || (address.address[0].toInt() and 0xfe) == 0xfc

    private fun subnet(address: Inet4Address, length: Int): String {
      val bits = address.address.fold(0L) { all, byte -> (all shl 8) or (byte.toLong() and 0xff) }
      val mask = (0xffffffffL shl (32 - length)) and 0xffffffffL
      return "${bits and mask}/$length"
    }
  }
}
