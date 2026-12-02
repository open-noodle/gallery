package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.ClientCertificate
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.http.FakeServer.Companion.json
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** What goes along with requests: `HttpClientManager.kt`. */
class CredentialsTest {
  @get:Rule val folder = TemporaryFolder()

  private val server = FakeServer().start()
  private val log by lazy { FileLog({ folder.root }, Redactor()) }
  private val cipher = MemoryCipher()
  private var now = 0L

  @After
  fun stop() = server.web.close()

  private fun cookies() =
    ProxyCookies(SealedFile(File(folder.root, "cookies"), cipher, ProxyCookies.serializer) { throw it }, now = { now })

  private fun sent(cookies: ProxyCookies): String? {
    server.requests.clear()
    send(RequestScope(server.web.url("/"), cookies = cookies.current()))
    return server.requests.single().headers["Cookie"]
  }

  private fun send(scope: RequestScope, path: String = "/x") {
    val request = Request.Builder().url(server.web.url(path)).tag(RequestScope::class.java, scope).build()
    patientClient(log).newCall(request).execute().close()
  }

  private fun set(vararg cookies: String) {
    server.answers["/x"] = { json("{}").newBuilder().apply { cookies.forEach { addHeader("Set-Cookie", it) } }.build() }
  }

  @Test
  fun `a proxy's cookies are kept across restarts, the server's token is not among them, and sign-out clears them`() {
    set("CF_Authorization=abc; Path=/; Max-Age=3600", "immich_access_token=t; Path=/; Max-Age=3600", "IMMICH_auth=t; Path=/; Max-Age=3600")
    now = System.currentTimeMillis()
    val first = cookies()
    sent(first)
    set()
    assertEquals("CF_Authorization=abc", sent(first))
    assertEquals("CF_Authorization=abc", sent(cookies()))
    assertFalse("abc" in File(folder.root, "cookies").readText())
    first.clear()
    assertNull(sent(first))
    assertNull(sent(cookies()))
  }

  @Test
  fun `a cookie is replaced, and dropped when it is over`() {
    now = System.currentTimeMillis()
    val jar = cookies()
    set("s=1; Path=/; Max-Age=60")
    sent(jar)
    set("s=2; Path=/; Max-Age=60")
    sent(jar)
    set()
    assertEquals("s=2", sent(jar))
    // Sixty seconds from when it was sent, which OkHttp's own clock says.
    now = System.currentTimeMillis() + 61_000
    assertNull(sent(jar))
  }

  @Test
  fun `cookies go to the origin and path that set them, whatever domain they name`() {
    now = System.currentTimeMillis()
    val jar = cookies()
    set("s=1; Path=/x; Max-Age=60; Domain=${server.web.hostName}")
    sent(jar)
    val url = server.web.url("/x")
    fun at(to: okhttp3.HttpUrl) = jar.current().load(to).map { it.name }
    assertEquals(listOf("s"), at(url))
    assertEquals(listOf("s"), at(server.web.url("/x/y")))
    set("secure=1; Path=/x; Max-Age=60; Secure")
    sent(jar)
    assertEquals("plain http carries no secure one", listOf("s"), at(url))
    for (to in listOf(
      url.newBuilder().port(url.port + 1).build(), url.newBuilder().scheme("https").build(),
      url.newBuilder().host("a.${url.host}").build(), server.web.url("/xy"), server.web.url("/"),
    )) assertEquals("$to", emptyList<String>(), at(to))
  }

  @Test
  fun `a cookie that arrives after they were cleared is dropped`() {
    now = System.currentTimeMillis()
    val jar = cookies()
    val before = RequestScope(server.web.url("/"), cookies = jar.current())
    set("proxy=alice; Path=/; Max-Age=60")
    jar.clear()
    send(before)
    set("proxy=bob; Path=/; Max-Age=60")
    assertNull(sent(jar))
    set()
    assertEquals("proxy=bob", sent(jar))
    send(before)
    assertNull("and an old request sends none of the new ones", server.requests.last().headers["Cookie"])
  }

  @Test
  fun `what a user set for one server is sent to no other origin`() {
    val scope = RequestScope(server.web.url("/api").newBuilder().username("u").password("p").build(), listOf(CustomHeader("X-Proxy", "s")), "token")
    send(scope)
    assertEquals("s", server.requests.last().headers["X-Proxy"])
    val other = FakeServer().start()
    patientClient(log).newCall(
      Request.Builder().url(other.web.url("/x")).tag(RequestScope::class.java, scope).build(),
    ).execute().close()
    assertEquals(listOf(null, null, null), listOf("X-Proxy", "Authorization", "Cookie").map { other.requests.single().headers[it] })
    other.web.close()
  }

  @Test
  fun `headers are found by origin, also after the server moved to https, and never by a lookalike`() {
    val ours = listOf(CustomHeader("X-Proxy", "s"))
    val stored = StoredNetwork(headersByOrigin = mapOf("http://nas.lan:80" to ours, "https://photos.test:8443" to ours))
    for (url in listOf("http://nas.lan/api", "https://nas.lan/api", "https://photos.test:8443/api")) assertEquals(url, ours, stored.headersFor(url.toHttpUrl()))
    for (url in listOf("http://nas.lan:81/", "https://nas.lan:8443/", "http://photos.test:8443/", "https://photos.test/", "https://demo.opennoodle.de/")) {
      assertEquals(url, emptyList<CustomHeader>(), stored.headersFor(url.toHttpUrl()))
    }
  }

  @Test
  fun `a header that cannot be sent is left out, not shown in an error`() {
    send(RequestScope(server.web.url("/"), listOf(CustomHeader("X-Bad", "s3crütvalue"), CustomHeader("X Bad", "v"), CustomHeader("X-Good", "v"))))
    assertEquals(listOf(null, "v"), listOf("X-Bad", "X-Good").map { server.requests.single().headers[it] })
    val settings = NetworkSettings(SealedFile(File(folder.root, "network"), cipher, StoredNetwork.serializer()) { })
    runBlocking { settings.setHeaders("http://a:80", listOf(CustomHeader("X-Bad", "\n"), CustomHeader("X-Good", "v"))) }
    assertEquals(listOf(CustomHeader("X-Good", "v")), settings.state.value.headersByOrigin["http://a:80"])
    runBlocking { settings.setHeaders("http://a:80", emptyList()) }
    assertEquals(emptyMap<String, Any>(), settings.state.value.headersByOrigin)
  }

  @Test
  fun `a failure or a redirect is never stored`() {
    val client = patientClient(log).newBuilder().cache(okhttp3.Cache(folder.newFolder(), 1_000_000)).followRedirects(true).build()
    fun get(path: String) = client.newCall(Request.Builder().url(server.web.url(path)).build()).execute().use { it.code }
    val stored = "public, max-age=3600"
    var code = 404
    server.answers["/missing"] = { json("{}", code).newBuilder().addHeader("Cache-Control", stored).build() }
    assertEquals(404, get("/missing"))
    code = 200
    assertEquals(200, get("/missing"))
    code = 500
    assertEquals("a success may be", 200, get("/missing"))
    var target = "/a"
    server.answers["/a"] = { json("{}", 201) }
    server.answers["/b"] = { json("{}", 202) }
    server.answers["/moved"] = { FakeServer.redirect(target, 301).newBuilder().addHeader("Cache-Control", stored).build() }
    assertEquals(201, get("/moved"))
    target = "/b"
    assertEquals(202, get("/moved"))
  }

  @Test
  fun `a server that wants a certificate gets the one that was chosen, as soon as it was chosen`() {
    val root = HeldCertificate.Builder().certificateAuthority(0).build()
    val ofServer = HeldCertificate.Builder().signedBy(root).addSubjectAlternativeName("localhost").build()
    val ofUser = HeldCertificate.Builder().signedBy(root).commonName("alice").build()
    val serverSide = HandshakeCertificates.Builder().heldCertificate(ofServer).addTrustedCertificate(root.certificate).build()
    val clientSide = HandshakeCertificates.Builder().addTrustedCertificate(root.certificate).build()
    val secure = FakeServer()
    secure.web.useHttps(serverSide.sslSocketFactory())
    secure.web.requireClientAuth()
    secure.start()
    var alias: String? = null
    val tls = ClientTls(
      object : ClientCertificateSource {
        override fun alias() = alias
        override fun isFor(host: String, port: Int) = host == "localhost" && port == secure.web.port
        override fun chain(alias: String): Array<X509Certificate> = arrayOf(ofUser.certificate, root.certificate)
        override fun key(alias: String): PrivateKey = ofUser.keyPair.private
      },
      clientSide.trustManager,
    )
    val client = galleryHttpClient(ClientIdentity("1", "m"), log, tls = tls)
    val discovery = Discovery(client, waits = patient) { emptyList() }
    val address = ServerAddress.parse("https://localhost:${secure.web.port}")!!
    val without = runBlocking { discovery.resolve(address) }
    assertTrue("$without", without == Discovered.Handshake || without == Discovered.Unreachable)
    assertEquals("the server saw nothing", 0, secure.requests.size)
    alias = "mine"
    tls.reload()
    client.connectionPool.evictAll()
    assertEquals(Discovered.Found(secure.web.url("/api").newBuilder().host("localhost").build()), runBlocking { discovery.resolve(address) })
    assertEquals("CN=alice", (secure.requests.first().handshake!!.peerCertificates.first() as X509Certificate).subjectX500Principal.name)
    val elsewhere = FakeServer()
    elsewhere.web.useHttps(serverSide.sslSocketFactory())
    elsewhere.web.requestClientAuth()
    elsewhere.start()
    runBlocking { discovery.resolve(ServerAddress.parse("https://localhost:${elsewhere.web.port}")!!) }
    assertTrue("another server that asks is shown none", elsewhere.requests.isNotEmpty() && elsewhere.requests.all { it.handshake!!.peerCertificates.isEmpty() })
    elsewhere.web.close()
    val stored = StoredNetwork(certificate = ClientCertificate("mine", false, "https://nas.lan:443"))
    assertEquals(
      listOf(true, false, false, false),
      listOf("nas.lan" to 443, "nas.lan" to 8443, "evil.test" to 443, "a.nas.lan" to 443).map { stored.certificateIsFor(it.first, it.second) },
    )
    assertFalse(StoredNetwork(certificate = ClientCertificate("mine", false)).certificateIsFor("nas.lan", 443))
    alias = null
    tls.reload()
    client.connectionPool.evictAll()
    assertTrue("removed again", runBlocking { discovery.resolve(address) } !is Discovered.Found)
    secure.web.close()
  }

  @Test
  fun `settings survive a restart sealed, and start empty when they cannot be read`() {
    val file = File(folder.root, "network")
    fun settings() = NetworkSettings(SealedFile(file, cipher, StoredNetwork.serializer()) { })
    val stored = StoredNetwork("https://photos.test", mapOf("https://photos.test:443" to listOf(CustomHeader("X-Key", "hush"))), ClientCertificate("mine", true, "https://photos.test:443"), LogLevel.Debug)
    runBlocking { settings().update { stored } }
    assertEquals(stored, settings().state.value)
    assertFalse("hush" in file.readText())
    assertFalse("hush" in "$stored${stored.headersByOrigin}" || "photos.test" in "$stored")
    cipher.lost = true
    assertEquals(StoredNetwork(), settings().state.value)
  }

  @Test
  fun `the log's level is the stored one, and a change is kept and works at once`() = runBlocking {
    val file = SealedFile(File(folder.root, "network"), cipher, StoredNetwork.serializer()) { }
    val scope = CoroutineScope(Dispatchers.Default)
    fun book(log: FileLog) = LogBook(log, NetworkSettings(file), scope, Dispatchers.Default)
    val first = FileLog({ File(folder.root, "log") }, Redactor())
    val book = book(first)
    assertEquals(LogLevel.Info, first.level)
    book.setLevel(LogLevel.Error)
    assertEquals(LogLevel.Error, first.level)
    val second = FileLog({ File(folder.root, "log") }, Redactor())
    assertEquals(LogLevel.Error, book(second).level.value)
    assertEquals(LogLevel.Error, second.level)
    scope.cancel()
  }

  @Test
  fun `what was logged is in what is read and exported, though the disk is slow`() = runBlocking {
    val disk = Dispatchers.IO.limitedParallelism(1)
    val log = FileLog({ Thread.sleep(200); File(folder.root, "log") }, Redactor(), executor = disk.asExecutor())
    val scope = CoroutineScope(Dispatchers.Default)
    val book = LogBook(log, NetworkSettings(SealedFile(File(folder.root, "network"), cipher, StoredNetwork.serializer()) { }), scope, disk) { listOf("about") }
    log.write(LogLevel.Warning, "t", "just now")
    assertTrue("just now" in book.read(10).single())
    val out = java.io.ByteArrayOutputStream()
    book.export(out)
    assertEquals(listOf("about", "just now"), out.toString(Charsets.UTF_8).trim().lines().map { it.substringAfter("t: ") })
    book.clear()
    assertEquals(emptyList<String>(), book.read(10))
    scope.cancel()
  }

  @Test
  fun `the log keeps what its level asks for and shows its newest lines`() {
    val log = FileLog({ File(folder.root, "log") }, Redactor(), maxBytes = 200, level = LogLevel.Info)
    log.write(LogLevel.Debug, "t", "quiet")
    repeat(10) { log.write(LogLevel.Info, "t", "line $it") }
    assertEquals(listOf("8", "9"), log.tail(2).map { it.substringAfterLast(' ') })
    assertTrue(log.tail(100).none { "quiet" in it })
    log.level = LogLevel.Debug
    log.write(LogLevel.Debug, "t", "quiet")
    assertTrue("quiet" in log.tail(1).single())
  }
}
