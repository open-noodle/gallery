package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.UnverifiedNetwork
import de.opennoodle.gallery.core.http.FakeServer.Companion.json
import de.opennoodle.gallery.core.http.FakeServer.Companion.page
import de.opennoodle.gallery.core.http.FakeServer.Companion.redirect
import de.opennoodle.gallery.core.http.FakeServer.Companion.refusal
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockResponse
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** `Session` and `AccountKey`, sign-out and a confirmed 401, offline; `mobile/lib/routing/auth_guard.dart`. */
class ServerConnectionTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val alice = AccountKey(RemoteId(0, 1), "a")
  private val bob = AccountKey(RemoteId(0, 2), "b")
  private val server = FakeServer().start()
  private val other = FakeServer().start()
  private val network = FakeNetwork()
  private val foreground = MutableStateFlow(false)
  private val log by lazy { FileLog({ folder.root }, Redactor()) }
  private var headers = listOf<CustomHeader>()
  private val store = object : SessionStore {
    @Volatile var value = StoredSession()
    override suspend fun load() = value
    override suspend fun save(stored: StoredSession) {
      value = stored
    }

    override suspend fun destroySecret(reason: de.opennoodle.gallery.core.api.SessionEnd) {
      value = value.copy(secret = null)
    }
  }
  private val sessions = runBlocking { SessionManager.restore(scope, store, emptyList()) { throw it } }
  private lateinit var connection: ServerConnection

  init {
    server.me("a-token", alice)
    server.answers["/api/x"] = { json("{}") }
    other.answers["/api/x"] = { json("{}") }
  }

  @After
  fun stop() {
    scope.cancel()
    server.web.close()
    other.web.close()
  }

  /** `GET /users/me` as a server does it: who the token belongs to, or 401. */
  private fun FakeServer.me(token: String, account: AccountKey) {
    answers["/api/users/me"] = { request ->
      if ("immich_access_token=$token" in request.headers["Cookie"].orEmpty()) {
        json("""{"id":"${account.userId}","email":"x","name":"x"}""")
      } else {
        refusal()
      }
    }
  }

  private fun FakeServer.endNow() {
    answers["/api/users/me"] = { refusal() }
    answers["/api/x"] = { refusal() }
  }

  /** Every host is this machine, as a home network's DNS would have it. */
  private fun http() = patientClient(log).newBuilder()
    .dns { listOf(java.net.InetAddress.getByName("127.0.0.1")) }.build()

  private fun connect(jar: ProxyCookies? = null, waits: ServerWaits = patient, client: OkHttpClient = http()): ServerConnection {
    val before = network.listeners
    return ServerConnection(scope, sessions, client, { headers }, network, foreground, log, jar, { _, origin -> origins += origin }, waits = waits).also {
      connection = it
      eventually("it listens to the network") { network.listeners > before }
    }
  }

  private val origins = mutableListOf<String>()

  private fun signIn(
    account: AccountKey = alice,
    endpoint: HttpUrl = server.web.url("/api"),
    token: String = "a-token",
    verifiedOn: String? = "home",
  ): Session = runBlocking { sessions.signIn(account, SessionSecret("$endpoint", token, SignedInUser("", ""), setOf(endpoint.origin), verified(endpoint, verifiedOn))) }

  private fun verified(endpoint: HttpUrl, on: String?): Set<String> =
    setOfNotNull(on?.let { if (endpoint.isLoopback) endpoint.origin else "${endpoint.origin} $it" })

  /** An address that is not this machine itself, for which loopback is exempt from the rule about networks. */
  private fun FakeServer.lan(): HttpUrl = web.url("/api").newBuilder().host("nas.lan").build()

  private fun connectOnLan() = connect()

  private fun get(path: String = "x", of: Session? = null): AppError? = runBlocking {
    try {
      transport(of).execute(ApiRequest("GET", listOf(path)))
      null
    } catch (e: AppException) {
      e.error
    }
  }

  private fun transport(of: Session? = null) = connection.transport(of ?: sessions.active?.session ?: Session(alice, -1))

  private fun assertStaysSignedIn(session: Session) {
    Thread.sleep(300)
    assertEquals(SessionState.Active(session), sessions.state.value)
  }

  @Test
  fun `a request goes to the session's server with its token, headers and password`() {
    connect()
    headers = listOf(CustomHeader("X-Proxy", "p"), CustomHeader("Cookie", "mine=1"))
    signIn(endpoint = server.web.url("/api").newBuilder().username("u").password("p").build())
    assertNull(get())
    val sent = server.requests.single()
    assertEquals("/api/x", sent.url.encodedPath)
    assertEquals("mine=1; immich_access_token=a-token; immich_auth_type=password; immich_is_authenticated=true", sent.headers["Cookie"])
    assertEquals(listOf("p", "Basic dTpw", "1"), listOf("X-Proxy", "Authorization", "x-gallery-app").map { sent.headers[it] })
  }

  @Test
  fun `signed out, nothing is sent`() {
    connect()
    assertEquals(AppError.Unauthorized, get())
    assertEquals(0, server.requests.size + other.requests.size)
    assertNull(connection.link.value)
  }

  @Test
  fun `work of an older session sends nothing`() {
    connect()
    val old = signIn()
    signIn()
    assertEquals(AppError.Unauthorized, get(of = old))
    assertEquals(0, server.requests.size)
  }

  @Test
  fun `a small picture is read whole or not at all`() {
    connect()
    val session = signIn()
    fun read(limit: Int = 8): Any = runBlocking {
      try {
        connection.picture(session, listOf("p"), listOf("d" to "1"), limit).decodeToString()
      } catch (e: AppException) {
        e.error
      }
    }
    server.answers["/api/p"] = { MockResponse(body = "12345678") }
    assertEquals("12345678", read())
    assertEquals("d=1", server.requests.last().url.query)
    assertEquals(AppError.Unreachable, read(7))
    server.answers["/api/p"] = { MockResponse.Builder().chunkedBody("12345678", 3).build() }
    assertEquals("12345678", read())
    assertEquals("a length nobody announced", AppError.Unreachable, read(7))
    server.answers["/api/p"] = { json("{}", 404) }
    assertEquals(AppError.Gone, read())
    server.answers["/api/p"] = { MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>").build() }
    assertEquals(AppError.Unreachable, read())
  }

  @Test
  fun `no redirect is followed`() {
    connect()
    headers = listOf(CustomHeader("X-Proxy", "p"))
    signIn()
    val elsewhere = other.web.url("/api/x").newBuilder().host(if (other.web.hostName == "localhost") "127.0.0.1" else "localhost").build()
    server.answers["/api/x"] = { redirect("$elsewhere", 307) }
    assertEquals(AppError.Unreachable, get())
    assertEquals("it is not even asked", 0, other.requests.size)
  }

  @Test
  fun `an image may come from another host, without the token`() {
    connect()
    val session = signIn()
    server.answers["/api/assets/1/thumbnail"] = { redirect("${other.web.url("/bucket/1")}", 302) }
    other.answers["/bucket/1"] = { json("image") }
    connection.client.newCall(connection.media(session, listOf("assets", "1", "thumbnail"), listOf("size" to "preview")).build()).execute().use {
      assertEquals("image", it.body.string())
    }
    assertEquals("size=preview", server.requests.single().url.query)
    assertNull(other.requests.single().headers["Cookie"])
  }

  @Test
  fun `a socket carries the token too`() {
    connect()
    val session = signIn()
    val opened = CountDownLatch(1)
    server.answers["/api/socket.io"] = {
      mockwebserver3.MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {}).build()
    }
    val socket = connection.openSocket(
      session, listOf("socket.io"), listOf("a" to "b"),
      object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) = opened.countDown()
      },
    )
    assertTrue(opened.awaitLong())
    assertTrue("immich_access_token=a-token" in server.requests.single().headers["Cookie"].orEmpty())
    socket.cancel()
  }

  // Identity

  @Test
  fun `a new address is sent nothing until it answered as the same user`() {
    connect()
    signIn(verifiedOn = null)
    assertNull(get())
    assertEquals(listOf("/api/users/me", "/api/x"), server.paths)
    assertNull(get())
    assertEquals("once", 3, server.requests.size)
    eventually("kept") { store.value.secret?.verified == setOf(server.web.url("/").origin) }
  }

  @Test
  fun `another user's server, another machine and a portal get nothing and end nothing`() {
    for (answer in listOf(
      { json("""{"id":"${bob.userId}"}""") },
      { refusal() },
      { page() },
      { json("""{"hello":1}""") },
      { json("{}", 500) },
    )) {
      server.requests.clear()
      server.answers["/api/users/me"] = { answer() }
      connect()
      val session = signIn(verifiedOn = null)
      assertEquals(AppError.Unreachable, get())
      assertEquals(setOf("/api/users/me"), server.paths.toSet())
      assertStaysSignedIn(session)
    }
  }

  @Test
  fun `on a new network a private plain http address is sent nothing before the user says yes`() {
    foreground.value = false
    connectOnLan()
    headers = listOf(CustomHeader("X-Proxy", "p"))
    val session = signIn(endpoint = server.lan().newBuilder().username("u").password("p").build())
    assertNull(get())
    network.moveTo("friend")
    server.requests.clear()
    assertEquals(AppError.UnverifiedNetwork, get())
    assertEquals("not even who it is", emptyList<String>(), server.paths)
    assertEquals("said", true, runBlocking { withTimeoutOrNull(LONG) { connection.link.first { it?.unverifiedNetwork != null } } }?.let { true })
    assertFalse(connection.link.value!!.isAvailable)
    assertTrue("it answers, though", runBlocking { connection.check() })
    val probe = server.requests.single()
    assertEquals(listOf("/api/server/ping", null, null, null), listOf(probe.url.encodedPath) + listOf("X-Proxy", "Authorization", "Cookie").map { probe.headers[it] })
    assertTrue(runBlocking { connection.approveNetwork(session, connection.link.value!!.unverifiedNetwork!!) })
    assertNull(get())
    eventually("kept") { store.value.secret?.verified.orEmpty().any { it.endsWith(" friend") } }
    eventually("no longer asked") { connection.link.value?.let { it.unverifiedNetwork == null } == true }
    network.moveTo("home")
    assertNull("and home is not forgotten", get())
  }

  @Test
  fun `approving a network where another server answers sends it one question and ends nothing`() {
    connectOnLan()
    val session = signIn(endpoint = server.lan())
    network.moveTo("friend")
    server.endNow()
    assertFalse(runBlocking { connection.approveNetwork(session, UnverifiedNetwork("friend")) })
    assertFalse("/api/x" in server.paths)
    assertStaysSignedIn(session)
    eventually("said") { connection.link.value?.notThisServer == true }
    assertEquals(AppError.UnverifiedNetwork, get())
    network.moveTo("home")
    server.me("a-token", alice)
    server.answers["/api/x"] = { json("{}") }
    runBlocking { connection.check() }
    assertNull(get())
  }

  @Test
  fun `a public plain http address is asked who it is on a new network, and works`() {
    // Through a proxy, so that a public name needs no public server.
    val proxy = java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", server.web.port))
    val client = http().newBuilder().proxy(proxy).dns { listOf(java.net.InetAddress.getByAddress(it, byteArrayOf(8, 8, 8, 8))) }.build()
    connect(client = client)
    signIn(endpoint = "http://photos.example.org/api".toHttpUrl())
    assertNull(get())
    assertEquals(listOf("/api/x"), server.paths)
    network.moveTo("café")
    server.requests.clear()
    assertNull(get())
    assertEquals(listOf("/api/users/me", "/api/x"), server.paths)
  }

  @Test
  fun `use moves to an address of the account, and to no other`() = runBlocking {
    connect()
    val session = signIn()
    other.me("a-token", alice)
    assertFalse("the user did not add it", connection.use(session, other.web.url("/api")))
    assertEquals("so it is not even asked", emptyList<String>(), other.paths)
    other.me("a-token", bob)
    assertEquals("another user's is not added", ServerConnection.Asked.AnotherServer, connection.allow(session, other.web.url("/api")))
    assertEquals(emptyList<String>(), origins)
    assertFalse(connection.use(session, other.web.url("/api")))
    other.me("a-token", alice)
    assertEquals(ServerConnection.Asked.Yes, connection.allow(session, other.web.url("/api")))
    assertEquals(listOf(other.web.url("/").origin), origins)
    other.requests.clear()
    other.me("a-token", bob)
    assertFalse(connection.use(session, other.web.url("/api")))
    assertNull(get())
    assertEquals("the live client stays where it was", listOf("/api/x"), server.paths)
    assertEquals(setOf("/api/users/me"), other.paths.toSet())
    other.me("a-token", alice)
    assertTrue(connection.use(session, other.web.url("/api")))
    eventually("the link names it") { connection.link.value?.address == "http://${other.web.hostName}:${other.web.port}" }
    other.requests.clear()
    assertNull(get())
    assertEquals(listOf("/api/x"), other.paths)
    assertEquals("${other.web.url("/api")}", store.value.secret?.endpoint)
    sessions.signIn(alice, store.value.secret!!)
    assertFalse("an older session moves nothing", connection.use(session, server.web.url("/api")))
  }

  @Test
  fun `a private plain http address of the account is not tried where it was never verified`() = runBlocking {
    connect()
    val session = signIn()
    other.me("a-token", alice)
    assertEquals("added on this one", ServerConnection.Asked.Yes, connection.allow(session, other.lan()))
    assertEquals(listOf("${other.lan().origin} home"), origins)
    assertTrue(connection.use(session, other.lan()))
    assertTrue(connection.use(session, server.web.url("/api")))
    network.moveTo("friend")
    other.requests.clear()
    assertFalse(connection.use(session, other.lan()))
    assertEquals(emptyList<String>(), other.paths)
  }

  @Test
  fun `a yes counts for the network that was shown`() = runBlocking {
    connect()
    val session = signIn(endpoint = server.lan())
    network.moveTo("friend")
    get()
    eventually("asked") { connection.link.value?.unverifiedNetwork != null }
    val shown = connection.link.value!!.unverifiedNetwork!!
    server.requests.clear()
    // Nobody has told the app yet.
    network.place = "cafe"
    assertFalse(connection.approveNetwork(session, shown))
    assertEquals("not a word of the token", emptyList<String>(), server.requests.filter { it.headers["Cookie"] != null }.map { it.url.encodedPath })
    get()
    eventually("asked again") { connection.link.value?.unverifiedNetwork == UnverifiedNetwork("cafe") }
    assertTrue(connection.approveNetwork(session, UnverifiedNetwork("cafe")))
  }

  // 401

  @Test
  fun `a 401 the server confirms ends the session`() {
    connect()
    signIn()
    server.endNow()
    assertEquals(AppError.Unauthorized, get())
    eventually("expired") { sessions.state.value == SessionState.Expired(alice) }
    assertNull(store.value.secret)
  }

  @Test
  fun `a 401 of one request alone ends nothing`() {
    connect()
    val session = signIn()
    server.answers["/api/x"] = { refusal("Elevated permission is required") }
    assertEquals(AppError.Unauthorized, get())
    eventually("asked") { "/api/users/me" in server.paths }
    assertStaysSignedIn(session)
    server.endNow()
    get()
    eventually("a later one is asked about again") { sessions.state.value == SessionState.Expired(alice) }
  }

  @Test
  fun `a proxy's 401 ends nothing`() {
    connect()
    val session = signIn()
    server.answers["/api/x"] = { page(401) }
    server.answers["/api/users/me"] = { page(401) }
    assertEquals(AppError.Unreachable, get())
    server.answers["/api/x"] = { refusal("x") }
    server.answers["/api/users/me"] = { json("", 401) }
    runBlocking { connection.check() }
    get()
    assertStaysSignedIn(session)
  }

  @Test
  fun `a late 401 for an old token never ends a newer session`() {
    connect()
    signIn()
    val hold = CountDownLatch(1)
    server.answers["/api/slow"] = {
      hold.awaitLong()
      refusal()
    }
    val late = Thread { get("slow") }.apply { start() }
    eventually("sent") { "/api/slow" in server.paths }
    server.me("new-token", alice)
    val session = signIn(token = "new-token")
    hold.countDown()
    late.join()
    assertStaysSignedIn(session)
  }

  @Test
  fun `a 401 on another network ends nothing, back home it does`() {
    connectOnLan()
    val session = signIn(endpoint = server.lan())
    val hold = CountDownLatch(1)
    server.answers["/api/x"] = {
      hold.awaitLong()
      refusal()
    }
    server.answers["/api/users/me"] = { refusal() }
    val inFlight = Thread { get() }.apply { start() }
    eventually("sent") { "/api/x" in server.paths }
    network.moveTo("friend")
    hold.countDown()
    inFlight.join()
    assertStaysSignedIn(session)
    network.moveTo("home")
    runBlocking { connection.check() }
    get()
    eventually("expired") { sessions.state.value == SessionState.Expired(alice) }
  }

  @Test
  fun `a screen notices that the session was ended while none was up`() {
    connect()
    signIn()
    foreground.value = true
    eventually("asked") { "/api/users/me" in server.paths }
    server.endNow()
    // Away and back, for as long as it takes to be seen away: in between is not long enough to be noticed on a busy machine.
    eventually("expired") {
      foreground.value = false
      Thread.sleep(100)
      foreground.value = true
      Thread.sleep(100)
      sessions.state.value == SessionState.Expired(alice)
    }
  }

  @Test
  fun `a proxy's cookie and the token go together`() {
    val jar = ProxyCookies(SealedFile(java.io.File(folder.root, "c"), MemoryCipher(), ProxyCookies.serializer) { throw it })
    connect(jar)
    signIn()
    server.answers["/api/x"] = { json("{}").newBuilder().addHeader("Set-Cookie", "CF_Authorization=abc; Path=/").build() }
    get()
    get()
    assertEquals(
      "CF_Authorization=abc; immich_access_token=a-token; immich_auth_type=password; immich_is_authenticated=true",
      server.requests.last().headers["Cookie"],
    )
  }

  // Reachability

  @Test
  fun `a server that refuses fails the first request, and the next at once without being asked`() {
    connect()
    val session = signIn()
    server.web.close()
    assertEquals(AppError.Unreachable, get())
    network.place = null
    assertEquals("without any network it is offline", AppError.Offline, get())
    assertStaysSignedIn(session)
    eventually("shown") { connection.link.value?.state == ServerState.Unreachable }
  }

  @Test
  fun `a server that accepts and never answers is known to be gone within five seconds`() {
    // When, is ReachabilityTest's, on a clock of its own. Here: that a request is given up then, and not when it would end itself.
    assertTrue(ServerWaits().run { patience + probe } <= 5_000)
    connect(waits = ServerWaits(patience = 50, probe = 50))
    signIn()
    server.answers.keys.forEach { server.answers[it] = { FakeServer.silent } }
    assertEquals(AppError.Unreachable, get())
    assertEquals(AppError.Unreachable, get())
    // Given up so soon, the first may not even have come.
    assertTrue("the second fails without asking", server.paths.count { it == "/api/x" } <= 1)
  }

  @Test
  fun `a server that trickles its headers is given up too`() {
    connect(waits = ServerWaits(patience = 50, probe = 300))
    signIn()
    server.answers["/api/server/ping"] = { FakeServer.trickle("""{"res":"pong"}""") }
    server.answers["/api/x"] = { FakeServer.silent }
    assertEquals(AppError.Unreachable, get())
  }

  @Test
  fun `a slow answer of a server that is there is waited for`() {
    connect(waits = ServerWaits(patience = 50, probe = LONG, doubtAgain = 50))
    signIn()
    val doubted = CountDownLatch(3)
    server.answers["/api/server/ping"] = {
      doubted.countDown()
      json("""{"res":"pong"}""")
    }
    server.answers["/api/x"] = {
      doubted.awaitLong()
      json("{}")
    }
    assertNull(get())
    assertEquals("it was doubted meanwhile", 0, doubted.count)
  }

  @Test
  fun `a captive portal is not the server`() {
    connect()
    val session = signIn()
    server.answers["/api/x"] = { page() }
    server.answers["/api/server/ping"] = { page() }
    assertEquals(AppError.Unreachable, get())
    assertFalse(runBlocking { connection.check() })
    server.answers["/api/server/ping"] = { redirect("${other.web.url("/login")}", 302) }
    assertFalse(runBlocking { connection.check() })
    assertEquals("nothing went to the portal", 0, other.requests.size)
    assertEquals("not asked again", 1, server.paths.count { it == "/api/x" })
    server.answers["/api/x"] = { json("{}") }
    server.answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
    assertTrue(runBlocking { connection.check() })
    assertNull(get())
    assertStaysSignedIn(session)
  }

  @Test
  fun `a page is not an image either, and fails what comes after it`() {
    connect()
    val session = signIn()
    server.answers["/api/assets/1/thumbnail"] = { page() }
    try {
      connection.client.newCall(connection.request(session, listOf("assets", "1", "thumbnail")).build()).execute().close()
      fail("taken for an image")
    } catch (e: ServerUnavailable) {
      assertEquals(AppError.Unreachable, e.error)
    }
    assertEquals(AppError.Unreachable, get())
    assertEquals(1, server.requests.size)
  }

  @Test
  fun `a proxy without its server is unreachable`() {
    connect()
    signIn()
    server.answers["/api/x"] = { json("{}", 502) }
    assertEquals(AppError.Unreachable, get())
    assertEquals(AppError.Unreachable, get())
    assertEquals("not asked again", 1, server.requests.size)
  }

  @Test
  fun `a body a proxy finds too large is not a server that is gone`() {
    connect()
    signIn()
    server.answers["/api/x"] = { page(413) }
    assertEquals(AppError.Validation(null), get())
    server.answers["/api/x"] = { json("{}") }
    assertNull(get())
  }

  @Test
  fun `cancelling a request says nothing about the server`() {
    connect()
    val session = signIn()
    server.answers["/api/x"] = { FakeServer.silent }
    val call = connection.client.newCall(connection.request(session, listOf("x")).build())
    val thread = Thread { try { call.execute().close() } catch (_: IOException) { } }.apply { start() }
    eventually("sent") { "/api/x" in server.paths }
    call.cancel()
    thread.join()
    server.answers["/api/x"] = { json("{}") }
    assertNull(get())
  }

  @Test
  fun `a screen learns that the server is back`() {
    foreground.value = true
    server.answers["/api/server/ping"] = { page() }
    connect()
    signIn()
    runBlocking {
      withTimeout(LONG) { connection.link.first { it?.state == ServerState.Unreachable } }
      server.answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
      withTimeout(LONG) { connection.link.first { it?.state == ServerState.Reachable } }
    }
    assertNull(get())
  }

  @Test
  fun `a screen that is up notices that the network took the server away, and gave it back`() {
    foreground.value = true
    connect()
    signIn()
    eventually("there") { connection.link.value?.state == ServerState.Reachable }
    server.answers["/api/server/ping"] = { page() }
    network.moveTo("café")
    eventually("away") { connection.link.value?.state == ServerState.Unreachable }
    server.answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
    val pings = server.paths.count { it == "/api/server/ping" }
    network.moveTo("home")
    eventually("back") { connection.link.value?.state == ServerState.Reachable }
    assertTrue(server.paths.count { it == "/api/server/ping" } > pings)
  }

  @Test
  fun `what is known about one server is not held against the next account's`() {
    connect()
    signIn()
    server.web.close()
    get()
    other.me("b-token", bob)
    signIn(bob, other.web.url("/api"), "b-token")
    assertNull(get())
    assertEquals(listOf("/api/x"), other.paths)
  }

  @Test
  fun `a server that moves to https is followed only to the same address`() = runBlocking {
    // What it answers over https is nothing, for as long as the probe waits.
    connect(waits = ServerWaits(probe = 3_000))
    signIn()
    server.answers["/api/server/ping"] = { redirect("https://elsewhere.test/api/server/ping") }
    assertFalse(connection.check())
    assertEquals("${server.web.url("/api")}", store.value.secret?.endpoint)
    val secure = server.web.url("/api").newBuilder().scheme("https").build()
    server.answers["/api/server/ping"] = { redirect("$secure/server/ping") }
    assertFalse("https does not answer there, so nothing moves", connection.check())
    assertEquals("${server.web.url("/api")}", store.value.secret?.endpoint)
  }

  @Test
  fun `an upload is not given up because the line is full`() {
    connect(waits = ServerWaits(patience = 10, probe = 10))
    val session = signIn()
    server.answers["/api/server/ping"] = { FakeServer.silent }
    server.answers["/api/assets"] = { json("{}").newBuilder().headersDelay(1, TimeUnit.SECONDS).build() }
    val request = connection.request(session, listOf("assets")).post(ByteArray(200_000).toRequestBody()).build()
    connection.client.newCall(request).execute().use { assertEquals(200, it.code) }
  }

  @Test
  fun `a body that gives up says nothing about the server, and is not sent again on another route`() {
    connect()
    val session = signIn()
    assertNull(get())
    val routes = connection.client.newBuilder().dns { listOf("127.0.0.1", "127.0.0.1").map(java.net.InetAddress::getByName) }.build()
    var written = 0
    val body = object : RequestBody() {
      override fun contentType() = null
      override fun contentLength() = 1_000_000L
      override fun writeTo(sink: BufferedSink) {
        written++
        sink.write(ByteArray(500_000))
        sink.flush()
        throw RequestWithdrawn("changed")
      }
    }
    val failure = runCatching { routes.newCall(connection.request(session, listOf("assets")).post(body).build()).execute() }.exceptionOrNull()
    assertTrue("$failure", failure is RequestWithdrawn)
    assertEquals(1, written)
    eventually("the server is there") { connection.link.value?.state == ServerState.Reachable }
    assertNull(get())
    assertEquals(0, server.paths.count { it == "/api/assets" })
  }

  @Test
  fun `the link names the server without its password`() {
    connect()
    signIn(endpoint = server.web.url("/api").newBuilder().username("u").password("pw").build())
    val link = runBlocking { withTimeoutOrNull(LONG) { connection.link.first { it != null } } }
    assertEquals("http://${server.web.hostName}:${server.web.port}", link?.address)
  }

  @Test
  fun `addresses are rebased onto the endpoint`() {
    fun rebased(path: String, endpoint: String) = ServerConnection.rebase("http://server.invalid$path".toHttpUrl(), endpoint.toHttpUrl()).toString()
    assertEquals("https://a.test/api/x?q=b%20c", rebased("/api/x?q=b%20c", "https://a.test/api"))
    assertEquals("http://a.test:81/photos/api/assets/a%2Fb", rebased("/api/assets/a%2Fb", "http://a.test:81/photos/api"))
  }
}
