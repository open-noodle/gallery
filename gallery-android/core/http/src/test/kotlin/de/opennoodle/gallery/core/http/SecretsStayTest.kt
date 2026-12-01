package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.http.FakeServer.Companion.json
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What a hostile server, network or neighbour could try to get: token, password, headers, certificate, another's answers. */
class SecretsStayTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val alice = AccountKey(RemoteId(0, 1), "a")
  private val bob = AccountKey(RemoteId(0, 2), "b")
  private val server = FakeServer().start()
  private val other = FakeServer().start()
  private val network = FakeNetwork()
  private val log by lazy { FileLog({ folder.root }, Redactor()) }
  private val headers = listOf(CustomHeader("X-Proxy", "proxysecret"))
  private val store = object : SessionStore {
    @Volatile var value = StoredSession()
    @Volatile var onSave: (StoredSession) -> Unit = {}
    override suspend fun load() = value
    override suspend fun save(stored: StoredSession) {
      onSave(stored)
      value = stored
    }

    override suspend fun destroySecret(reason: de.opennoodle.gallery.core.api.SessionEnd) {
      value = value.copy(secret = null)
    }
  }
  private val sessions = runBlocking { SessionManager.restore(scope, store, emptyList()) { } }
  private lateinit var connection: ServerConnection

  init {
    server.me("a-token", alice)
    for (path in listOf("/api/x", "/evil")) {
      server.answers[path] = { json("{}") }
      other.answers[path] = { json("{}") }
    }
  }

  @After
  fun stop() {
    scope.cancel()
    server.web.close()
    other.web.close()
  }

  private fun FakeServer.me(token: String, account: AccountKey) {
    answers["/api/users/me"] = { request ->
      if ("immich_access_token=$token" in request.headers["Cookie"].orEmpty()) json("""{"id":"${account.userId}"}""") else refusal("x")
    }
  }

  private fun http(tls: ClientTls? = null): OkHttpClient =
    galleryHttpClient(ClientIdentity("1", "m"), log, tls).newBuilder().dns { listOf(InetAddress.getByName("127.0.0.1")) }.build()

  private fun connect(client: OkHttpClient = http(), jar: ProxyCookies? = null) =
    ServerConnection(scope, sessions, client, { headers }, network, MutableStateFlow(false), log, jar).also { connection = it }

  private fun FakeServer.at(host: String, path: String = "/api"): HttpUrl = web.url(path).newBuilder().host(host).build()

  private fun signIn(account: AccountKey = alice, endpoint: HttpUrl = server.web.url("/api"), token: String = "a-token", on: String? = "home"): Session =
    runBlocking {
      val verified = setOfNotNull(on?.let { if (endpoint.isHttps || endpoint.isLoopback) endpoint.origin else "${endpoint.origin} $it" })
      sessions.signIn(account, SessionSecret("$endpoint", token, SignedInUser("", ""), setOf(endpoint.origin), verified))
    }

  private fun call(session: Session, method: String = "GET", path: String = "x", body: String? = null): AppError? =
    runBlocking { ask(session, method, path, body) }

  private suspend fun ask(session: Session, method: String = "GET", path: String = "x", body: String? = null): AppError? = try {
    connection.transport(session).execute(ApiRequest(method, listOf(path), body = body))
    null
  } catch (e: AppException) {
    e.error
  }

  private fun eventually(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 8_000_000_000
    while (!condition()) {
      if (System.nanoTime() > deadline) fail(what)
      Thread.sleep(10)
    }
  }

  private fun secretsAt(server: FakeServer) = server.requests.flatMap { request ->
    listOfNotNull(
      request.headers["Cookie"]?.takeIf { "immich_access_token" in it }?.let { "token on ${request.url.encodedPath}" },
      request.headers["X-Proxy"]?.let { "header on ${request.url.encodedPath}" },
      request.headers["Authorization"]?.let { "password on ${request.url.encodedPath}" },
      request.body?.utf8()?.takeIf { "secretbody" in it }?.let { "body on ${request.url.encodedPath}" },
    )
  }

  private fun trusted(vararg names: String): HandshakeCertificates {
    val held = HeldCertificate.Builder().apply { names.forEach(::addSubjectAlternativeName) }.build()
    return HandshakeCertificates.Builder().heldCertificate(held).addTrustedCertificate(held.certificate).build()
  }

  // Redirects

  @Test
  fun `a body is not sent on to another host`() {
    connect()
    val session = signIn()
    server.answers["/api/unlock"] = { redirect("${other.at("evil.test", "/evil")}", 307) }
    call(session, "POST", "unlock", "secretbody")
    assertEquals(emptyList<String>(), secretsAt(other))
  }

  @Test
  fun `another port of the same host is another server`() {
    connect()
    val session = signIn(endpoint = server.at("nas.lan"))
    server.answers["/api/x"] = { redirect("${other.at("nas.lan", "/evil")}", 302) }
    assertEquals(AppError.Unreachable, call(session))
    assertEquals(0, other.requests.size)
  }

  @Test
  fun `https does not redirect to http`() {
    val tls = trusted("nas.lan")
    val secure = FakeServer()
    secure.web.useHttps(tls.sslSocketFactory())
    secure.start()
    connect(http().newBuilder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build())
    val session = signIn(endpoint = secure.at("nas.lan"))
    secure.answers["/api/unlock"] = { redirect("${other.at("nas.lan", "/evil")}", 307) }
    call(session, "POST", "unlock", "secretbody")
    assertEquals(emptyList<String>(), secretsAt(other))
    secure.answers["/api/photo"] = { redirect("${other.at("nas.lan", "/evil")}", 302) }
    connection.client.newCall(connection.media(session, listOf("photo")).build()).execute().use { assertEquals(302, it.code) }
    assertEquals("nor does a photo", 0, other.requests.size)
    secure.web.close()
  }

  @Test
  fun `a socket's handshake is not redirected, and is opened in one way only`() {
    connect()
    val session = signIn()
    server.answers["/api/socket.io"] = { redirect("${other.at("evil.test", "/evil")}", 302) }
    val failed = CountDownLatch(2)
    val listener = object : WebSocketListener() {
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = failed.countDown()
    }
    connection.openSocket(session, listOf("socket.io"), emptyList(), listener)
    connection.client.newWebSocket(connection.request(session, listOf("socket.io")).build(), listener)
    assertTrue(failed.await(5, TimeUnit.SECONDS))
    assertEquals(0, other.requests.size)
    assertEquals("the second was not sent", 1, server.requests.size)
  }

  // Networks

  @Test
  fun `a private address on a new network gets no token, and no probe with headers or a password`() {
    connect()
    val session = signIn(endpoint = server.at("nas.lan").newBuilder().username("u").password("p").build())
    call(session)
    network.moveTo("cafe")
    server.requests.clear()
    call(session)
    server.answers["/api/server/ping"] = { json("{}", 404) }
    runBlocking { connection.check() }
    assertEquals(emptyList<String>(), secretsAt(server))
  }

  @Test
  fun `a name is private when it resolves to something private`() {
    connect()
    val session = signIn(endpoint = server.at("photos.example.org"), on = null)
    assertEquals(AppError.UnverifiedNetwork, call(session))
    assertEquals(0, server.requests.size)
  }

  @Test
  fun `an address the user did not add gets no token`() {
    connect()
    val session = signIn()
    runBlocking { connection.use(session, other.at("evil.test")) }
    assertEquals(0, other.requests.size)
  }

  @Test
  fun `a network that changes while the server is asked who it is was not verified`() {
    val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", server.web.port))
    connect(http().newBuilder().proxy(proxy).dns { listOf(InetAddress.getByAddress(it, byteArrayOf(8, 8, 8, 8))) }.build())
    val session = signIn(endpoint = HttpUrl.Builder().scheme("http").host("photos.example.org").addPathSegment("api").build(), on = "elsewhere")
    server.answers["/api/users/me"] = {
      network.moveTo("cafe")
      json("""{"id":"${alice.userId}"}""")
    }
    call(session)
    assertFalse("/api/x" in server.paths)
    assertEquals(setOf("http://photos.example.org:80 elsewhere"), store.value.secret?.verified)
  }

  @Test
  fun `a connection opened on another network carries nothing`() {
    var moves = false
    val client = http().newBuilder().eventListener(object : EventListener() {
      override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        if (moves) network.moveTo("cafe")
      }
    }).build()
    connect(client)
    val session = signIn(endpoint = server.at("nas.lan"))
    moves = true
    call(session)
    assertEquals(emptyList<String>(), secretsAt(server))
  }

  @Test
  fun `a connection is not taken along to another network, nor found by it`() {
    connect()
    val session = signIn(endpoint = server.at("nas.lan"))
    call(session)
    // The pool does not know yet, and the place comes back while the connection is still of the other.
    network.place = "cafe"
    assertEquals(AppError.UnverifiedNetwork, call(session))
    network.place = "home"
    assertEquals(null, call(session))
    assertEquals(2, server.requests.size)
  }

  @Test
  fun `no network is no place`() {
    connect()
    network.place = null
    val session = signIn(endpoint = server.at("nas.lan"), on = "")
    assertTrue(call(session) is AppError)
    network.place = ""
    assertTrue(call(session) is AppError)
    assertEquals(emptyList<String>(), secretsAt(server))
  }

  @Test
  fun `a name that only looks like this device is not this device`() {
    connect()
    val session = signIn(endpoint = server.at("127.evil.test"))
    network.moveTo("cafe")
    assertEquals(AppError.UnverifiedNetwork, call(session))
    assertEquals(0, server.requests.size)
  }

  @Test
  fun `a socket is not opened on a network that was not verified`() {
    connect()
    val session = signIn(endpoint = server.at("nas.lan"))
    network.moveTo("cafe")
    val failed = CountDownLatch(1)
    connection.openSocket(session, listOf("socket.io"), emptyList(), object : WebSocketListener() {
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = failed.countDown()
    })
    assertTrue(failed.await(5, TimeUnit.SECONDS))
    assertEquals(0, server.requests.size)
  }

  @Test
  fun `a socket goes by where it really connects, not by where it was asked for`() {
    val go = CountDownLatch(1)
    val waiting = CountDownLatch(1)
    var moves = false
    val client = http().newBuilder()
      .dns {
        if (moves) network.place = "cafe"
        listOf(InetAddress.getByName("127.0.0.1"))
      }
      .addInterceptor { chain ->
        if (chain.request().header("Upgrade") != null) {
          waiting.countDown()
          go.await(5, TimeUnit.SECONDS)
        }
        chain.proceed(chain.request())
      }.build()
    connect(client)
    val session = signIn(endpoint = server.at("old.test").newBuilder().scheme("https").build())
    val failed = CountDownLatch(1)
    connection.openSocket(session, listOf("socket.io"), emptyList(), object : WebSocketListener() {
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = failed.countDown()
    })
    waiting.await()
    val lan = server.at("nas.lan")
    runBlocking { sessions.update(session) { it.copy(endpoint = "$lan", verified = setOf("${lan.origin} home")) } }
    moves = true
    go.countDown()
    assertTrue(failed.await(5, TimeUnit.SECONDS))
    assertEquals(0, server.requests.size)
  }

  @Test
  fun `a name that resolves to something public and then to something private gets nothing`() {
    var lookups = 0
    val client = http().newBuilder().dns {
      if (lookups++ % 2 == 0) listOf(InetAddress.getByAddress(it, byteArrayOf(8, 8, 8, 8))) else listOf(InetAddress.getByName("127.0.0.1"))
    }.build()
    connect(client)
    val session = signIn(endpoint = server.at("photos.example.org"), on = "x")
    call(session)
    runBlocking { connection.check() }
    assertEquals(emptyList<String>(), secretsAt(server))
  }

  @Test
  fun `a certificate is shown to its own server only, not to where a photo is kept`() {
    val root = HeldCertificate.Builder().certificateAuthority(0).build()
    val ofServer = HeldCertificate.Builder().signedBy(root).addSubjectAlternativeName("bucket.test").build()
    val ofUser = HeldCertificate.Builder().signedBy(root).commonName("alice").build()
    val bucket = FakeServer()
    bucket.web.useHttps(
      HandshakeCertificates.Builder().heldCertificate(ofServer).addTrustedCertificate(root.certificate).build().sslSocketFactory(),
    )
    bucket.web.requestClientAuth()
    bucket.start()
    bucket.answers["/photo"] = { json("photo") }
    val source = object : ClientCertificateSource {
      override fun alias() = "a"
      override fun isFor(host: String, port: Int) = host == "nas.lan"
      override fun chain(alias: String): Array<X509Certificate> = arrayOf(ofUser.certificate, root.certificate)
      override fun key(alias: String): PrivateKey = ofUser.keyPair.private
    }
    connect(http(ClientTls(source, HandshakeCertificates.Builder().addTrustedCertificate(root.certificate).build().trustManager)))
    val session = signIn()
    server.answers["/api/photo"] = { redirect("${bucket.at("bucket.test", "/photo")}", 302) }
    connection.client.newCall(connection.media(session, listOf("photo")).build()).execute().use { assertEquals("photo", it.body.string()) }
    assertEquals(emptyList<Any>(), bucket.requests.flatMap { it.handshake!!.peerCertificates })
    assertEquals(emptyList<String>(), secretsAt(bucket))
    bucket.web.close()
  }

  // Sessions

  @Test
  fun `a request that waited is not sent for whoever signed in meanwhile`() {
    connect()
    val session = signIn()
    val hold = CountDownLatch(1)
    server.answers["/api/slow"] = {
      hold.await(20, TimeUnit.SECONDS)
      json("{}")
    }
    val busy = (1..64).map { scope.async { ask(session, path = "slow") } }
    eventually("all busy") { server.paths.count { it == "/api/slow" } >= 64 }
    val late = scope.async { ask(session, "DELETE") }
    Thread.sleep(200)
    runBlocking { sessions.signOut() }
    other.me("b-token", bob)
    signIn(bob, other.web.url("/api"), "b-token")
    hold.countDown()
    runBlocking {
      busy.awaitAll()
      assertEquals(AppError.Unauthorized, late.await())
    }
    assertEquals(0, other.requests.count { it.method == "DELETE" })
  }

  @Test
  fun `a request that names no session is not sent`() {
    connect()
    signIn()
    val request = okhttp3.Request.Builder().url("http://server.invalid/api/x").build()
    try {
      connection.client.newCall(request).execute().close()
      fail("sent")
    } catch (e: ServerUnavailable) {
      assertEquals(AppError.Unauthorized, e.error)
    }
    assertEquals(0, server.requests.size)
  }

  @Test
  fun `work of a session that ends while the server is asked who it is is not sent`() {
    connect()
    val session = signIn(on = null)
    val hold = CountDownLatch(1)
    server.answers["/api/users/me"] = {
      hold.await(3, TimeUnit.SECONDS)
      json("""{"id":"${alice.userId}"}""")
    }
    val waiting = Thread { call(session, "POST", body = "{}") }.apply { start() }
    eventually("asked") { "/api/users/me" in server.paths }
    runBlocking { sessions.signOut() }
    hold.countDown()
    waiting.join()
    assertFalse("/api/x" in server.paths)
  }

  @Test
  fun `a late answer about one account's server says nothing about the next's`() {
    connect()
    val session = signIn(on = null)
    val hold = CountDownLatch(1)
    server.answers["/api/users/me"] = {
      hold.await(3, TimeUnit.SECONDS)
      refusal()
    }
    val waiting = Thread { call(session) }.apply { start() }
    eventually("asked") { "/api/users/me" in server.paths }
    other.me("b-token", bob)
    assertEquals(null, call(signIn(bob, other.web.url("/api"), "b-token")))
    hold.countDown()
    waiting.join()
    Thread.sleep(200)
    assertFalse(connection.link.value!!.notThisServer)
  }

  @Test
  fun `a key store that fails while a server is verified ends the session in order`() {
    connect()
    val session = signIn(on = null)
    store.onSave = { if (it.secret?.verified.orEmpty().isNotEmpty()) throw java.security.KeyStoreException("gone") }
    call(session)
    eventually("ended") { sessions.state.value == SessionState.Expired(alice) }
    assertEquals(null, store.value.secret)
  }

  @Test
  fun `a proxy's cookie that comes after sign-out is not the next user's`() {
    val jar = ProxyCookies(SealedFile(java.io.File(folder.root, "c"), MemoryCipher(), ProxyCookies.serializer) { throw it })
    connect(jar = jar)
    val session = signIn()
    val hold = CountDownLatch(1)
    server.answers["/api/slow"] = {
      hold.await(5, TimeUnit.SECONDS)
      json("{}").newBuilder().addHeader("Set-Cookie", "authelia=alice-proxy; Path=/").build()
    }
    val waiting = Thread { call(session, path = "slow") }.apply { start() }
    eventually("sent") { "/api/slow" in server.paths }
    runBlocking { sessions.signOut() }
    jar.clear()
    server.me("b-token", bob)
    val second = signIn(bob, token = "b-token")
    hold.countDown()
    waiting.join()
    call(second)
    assertFalse("authelia" in server.requests.last().headers["Cookie"].orEmpty())
  }

  @Test
  fun `a cache on a derived client keeps nothing of an account`() {
    connect()
    val session = signIn()
    server.answers["/api/x"] = { request ->
      json("for " + Regex("token=(\\w-token)").find(request.headers["Cookie"].orEmpty())?.groupValues?.get(1)).newBuilder()
        .addHeader("Cache-Control", "private, max-age=86400").build()
    }
    val cached = connection.client.newBuilder().cache(okhttp3.Cache(folder.newFolder("cache"), 1_000_000)).build()
    fun get(of: Session) = cached.newCall(connection.request(of, listOf("x")).build()).execute().use { it.body.string() }
    assertEquals("for a-token", get(session))
    server.me("b-token", bob)
    assertEquals("for b-token", get(signIn(bob, token = "b-token")))
    assertEquals(0, cached.cache!!.size())
  }
}
