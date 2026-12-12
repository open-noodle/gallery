package de.opennoodle.gallery.app.platform

import de.opennoodle.gallery.app.platform.NetworkFacts.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class NetworkFactsTest {
  private fun ip(text: String) = InetAddress.getByName(text)

  private val home = NetworkFacts(
    setOf(Kind.Wifi), listOf(ip("192.168.1.1"), ip("fe80::1234")), listOf(ip("192.168.1.1"), ip("2001:db8::53")),
    listOf(ip("192.168.1.20") to 24, ip("2001:db8::20") to 64), ip("192.168.1.1"), "fritz.box",
  )
  private val vpn = NetworkFacts(setOf(Kind.Vpn), addresses = listOf(ip("100.64.0.7") to 32))
  private val phone = NetworkFacts(setOf(Kind.Cellular), listOf(ip("10.1.1.1")), addresses = listOf(ip("10.1.1.2") to 30))

  private fun of(active: NetworkFacts, vararg below: NetworkFacts) = NetworkFacts.fingerprint(active, below.toList())

  @Test
  fun `the same network is the same, whatever address this phone or the provider's prefix has today`() {
    assertEquals(
      of(home),
      of(home.copy(nameServers = listOf(ip("2001:db8:1::53"), ip("192.168.1.1")), addresses = listOf(ip("192.168.1.99") to 24, ip("2001:db8:1::99") to 64))),
    )
  }

  @Test
  fun `each thing that differs makes another network`() {
    val others = listOf(
      home.copy(kinds = setOf(Kind.Ethernet)),
      home.copy(gateways = listOf(ip("192.168.1.1"), ip("fe80::9999"))),
      home.copy(nameServers = listOf(ip("192.168.1.2"))),
      home.copy(addresses = listOf(ip("192.168.1.20") to 25)),
      home.copy(addresses = listOf(ip("192.168.2.20") to 24)),
      home.copy(dhcpServer = ip("192.168.1.3")),
      home.copy(domains = "lan"),
    )
    assertEquals(others.size + 1, (others + home).map { of(it) }.toSet().size)
  }

  @Test
  fun `a VPN is told by what it runs over, for the addresses it leaves to it`() {
    assertNotEquals(of(home), of(vpn, home))
    assertNotEquals(of(vpn, home), of(vpn, home.copy(gateways = listOf(ip("192.168.1.1"), ip("fe80::9999")))))
    assertEquals("a phone network beside a Wi-Fi says nothing", of(vpn, home), of(vpn, home, phone, vpn))
    assertNotNull(of(vpn, phone))
    assertNull("nor is the VPN alone a place", of(vpn))
  }

  @Test
  fun `a kind of network alone is no place`() {
    assertNull(of(NetworkFacts(setOf(Kind.Wifi))))
    assertNull(of(NetworkFacts(setOf(Kind.Wifi), gateways = listOf(ip("2001:db8::1")))))
    assertNull(of(vpn, NetworkFacts(setOf(Kind.Wifi))))
  }

  @Test
  fun `without a VPN only the network in use counts`() {
    assertEquals(of(home), of(home, phone))
  }
}
