package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.model.AppError
import okhttp3.Address
import okhttp3.Authenticator
import okhttp3.Connection
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.Handshake
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Route
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import javax.net.SocketFactory

/** The last look before something secret goes out, rule by rule. */
class PlacesTest {
  private val network = FakeNetwork("home")
  private val places = Places(network, Dns { listOf(InetAddress.getByAddress(it, byteArrayOf(8, 8, 8, 8))) })
  private val listening = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
  private val lan = "http://nas.lan/api/x".toHttpUrl()
  private val public = "http://photos.example.org/api/x".toHttpUrl()

  @After
  fun stop() = listening.close()

  private fun open(): Socket = places.sockets.createSocket().apply { connect(listening.localSocketAddress, 1_000) }

  private fun connection(socket: Socket, remote: String, proxy: Proxy = Proxy.NO_PROXY): Connection = object : Connection {
    override fun route() = Route(
      Address(
        "x", 80, Dns.SYSTEM, SocketFactory.getDefault(), null, null, null, Authenticator.NONE, null, listOf(Protocol.HTTP_1_1),
        listOf(ConnectionSpec.CLEARTEXT), ProxySelector.getDefault(),
      ),
      proxy, InetSocketAddress(InetAddress.getByName(remote), 80),
    )
    override fun socket() = socket
    override fun handshake(): Handshake? = null
    override fun protocol() = Protocol.HTTP_1_1
  }

  private fun error(guard: Guard, url: okhttp3.HttpUrl, connection: Connection?): AppError? =
    guard.objection(url, connection)?.let { (it as Refused).unavailable.error }

  @Test
  fun `a verified private address on its own network, over a connection of that network`() {
    assertNull(error(places.guard("home", allowPrivate = true), lan, connection(open(), "192.168.1.5")))
  }

  @Test
  fun `not where it was not allowed, by name or by what it connected to`() {
    val guard = places.guard("home", allowPrivate = false)
    assertEquals(AppError.UnverifiedNetwork, error(guard, lan, connection(open(), "8.8.8.8")))
    assertEquals(AppError.UnverifiedNetwork, error(guard, public, connection(open(), "192.168.1.5")))
    assertNull(error(guard, public, connection(open(), "8.8.8.8")))
    val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("192.168.1.9", 3128))
    assertNull("a proxy's own address says nothing", error(guard, public, connection(open(), "192.168.1.9", proxy)))
  }

  @Test
  fun `not once the network has changed, nor without one`() {
    val guard = places.guard("home", allowPrivate = true)
    val socket = open()
    network.place = "cafe"
    assertEquals(AppError.Unreachable, error(guard, lan, connection(socket, "192.168.1.5")))
    assertEquals(AppError.Unreachable, error(guard, lan, null))
    network.place = null
    assertEquals(AppError.Offline, error(guard, lan, null))
    assertTrue(error(places.guard(null, allowPrivate = true), lan, null) is AppError)
    network.place = ""
    assertTrue(error(places.guard("", allowPrivate = true), lan, null) is AppError)
  }

  @Test
  fun `not on a connection opened elsewhere, which no one gets again`() {
    network.place = "cafe"
    val socket = open()
    network.place = "home"
    assertEquals(AppError.Unreachable, error(places.guard("home", allowPrivate = true), lan, connection(socket, "192.168.1.5")))
    assertTrue(socket.isClosed)
    assertEquals(AppError.Unreachable, error(places.guard("home", allowPrivate = true), lan, connection(Socket(), "192.168.1.5")))
  }

  @Test
  fun `a connection during which the network changed is of no network`() {
    val sockets = PlacedSockets { network.place.also { network.place = "cafe" } }
    val socket = sockets.createSocket().apply { connect(listening.localSocketAddress, 1_000) } as PlacedSockets.Placed
    assertNull(socket.place)
  }

  @Test
  fun `https and this device need no network, but a session`() {
    network.place = null
    for (url in listOf("https://nas.lan/x", "http://localhost/x", "http://127.0.0.1/x")) {
      assertNull(url, error(places.guard(null, allowPrivate = false), url.toHttpUrl(), null))
      assertEquals(AppError.Unauthorized, error(places.guard(null, allowPrivate = false) { false }, url.toHttpUrl(), null))
    }
  }

  @Test
  fun `a socket connects on its network, and to a private address only when allowed`() {
    fun connect(url: okhttp3.HttpUrl, place: String?, allowed: Boolean): AppError? = try {
      places.pinned(Places.Pin().apply { where = Places.Pin.Where(url, place, allowed) }).createSocket().use { it.connect(listening.localSocketAddress, 1_000) }
      null
    } catch (e: Refused) {
      e.unavailable.error
    }
    assertNull(connect(lan, "home", true))
    assertEquals("whatever its name", AppError.UnverifiedNetwork, connect(public, "home", false))
    assertEquals(AppError.Unreachable, connect(lan, "cafe", true))
    assertTrue(connect(lan, null, true) is AppError)
    assertNull(connect("https://nas.lan/".toHttpUrl(), null, false))
    try {
      places.pinned(Places.Pin()).createSocket().use { it.connect(listening.localSocketAddress, 1_000) }
      fail("nobody said where to")
    } catch (_: Refused) {
    }
  }

  @Test
  fun `a socket during whose opening the network changed is closed`() {
    var asked = 0
    val moving = object : NetworkState {
      override val changes = network.changes
      override fun isConnected() = true
      override fun fingerprint() = if (asked++ == 0) "home" else "cafe"
    }
    val socket = Places(moving, Dns.SYSTEM).pinned(Places.Pin().apply { where = Places.Pin.Where(lan, "home", true) }).createSocket()
    try {
      socket.connect(listening.localSocketAddress, 1_000)
      fail("connected")
    } catch (e: Refused) {
      assertTrue(socket.isClosed)
    }
  }

  @Test
  fun `a private address names a server only together with its network`() {
    assertEquals("https://nas.lan:443", places.accountKey("https://nas.lan/api".toHttpUrl(), "home"))
    assertEquals("http://nas.lan:80 home", places.accountKey(lan, "home"))
    assertNull(places.accountKey(lan, null))
    assertEquals("http://photos.example.org:80", places.accountKey(public, "home"))
    assertEquals("http://localhost:2283", places.accountKey("http://localhost:2283/".toHttpUrl(), null))
    assertEquals(
      listOf("http://nas.lan:443", "http://nas.lan:443 home", "http://nas.lan:80", "http://nas.lan:80 home"),
      places.accountKeysBefore("https://nas.lan/api".toHttpUrl(), "home"),
    )
    assertEquals(listOf("http://nas.lan:8443"), places.accountKeysBefore("https://nas.lan:8443/api".toHttpUrl(), null))
    assertEquals(emptyList<String>(), places.accountKeysBefore(lan, "home"))
  }

  @Test
  fun `what is remembered of a verified address`() {
    assertEquals("https://nas.lan:443", places.entry("https://nas.lan/api".toHttpUrl(), null))
    assertEquals("http://nas.lan:80 home", places.entry(lan, places.place()))
    assertNull(places.entry(lan, null))
    assertTrue(places.isPrivate(lan))
    assertEquals(false, places.isPrivate(public))
    try {
      Places(network, Dns { throw java.net.UnknownHostException(it) }).isPrivate(public)
      fail("guessed")
    } catch (_: java.net.UnknownHostException) {
    }
  }

  @Test
  fun `a public address is on the local network where this device's own subnet has it`() {
    val address = InetAddress.getByName("2001:db8:1:2::5")
    val places = Places(network, Dns { listOf(address) })
    val url = "https://photos.example.org/api".toHttpUrl()
    assertEquals(false, places.isLocal(url))
    network.onLink = address
    assertEquals(true, places.isLocal(url))
    assertEquals("which says nothing about what may be sent to it", false, places.isPrivate("http://photos.example.org/api".toHttpUrl()))
  }

  @Test
  fun `a server is on the local network by its name or by what its name means, with https too, and this device is not`() {
    val lanDns = Places(network, Dns { listOf(InetAddress.getByAddress(it, byteArrayOf(10, 0, 0, 5))) })
    val noDns = Places(network, Dns { throw java.net.UnknownHostException(it) })
    val urls = listOf("http://nas.lan/api", "https://nas.lan/api", "http://192.168.1.5/api", "https://photos.example.org/api", "http://127.0.0.1:1/api", "http://localhost/api")
      .map { it.toHttpUrl() }
    assertEquals(listOf(true, true, true, false, false, false), urls.map(places::isLocal))
    assertEquals(listOf(true, true, true, true, false, false), urls.map(lanDns::isLocal))
    assertEquals("a name nobody knows is no reason to ask", listOf(true, true, true, false, false, false), urls.map(noDns::isLocal))
  }
}
