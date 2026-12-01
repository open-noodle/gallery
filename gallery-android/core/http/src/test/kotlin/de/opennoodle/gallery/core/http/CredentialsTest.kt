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
    galleryHttpClient(ClientIdentity("1", "m"), log, cookies).newCall(Request.Builder().url(server.web.url("/x")).build()).execute().close()
    return server.requests.single().headers["Cookie"]
  }

  private fun set(vararg cookies: String) {
    server.answers["/x"] = { json("{}").newBuilder().apply { cookies.forEach { addHeader("Set-Cookie", it) } }.build() }
  }

  @Test
  fun `a proxy's cookies are kept across restarts, the server's token is not among them, and sign-out clears them`() {
    set("CF_Authorization=abc; Path=/; Max-Age=3600", "immich_access_token=t; Path=/; Max-Age=3600")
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
    now += 61_000
    assertNull(sent(jar))
  }

  @Test
  fun `cookies go to their own host only`() {
    now = System.currentTimeMillis()
    val jar = cookies()
    set("s=1; Path=/; Max-Age=60")
    sent(jar)
    val other = if (server.web.hostName == "localhost") "127.0.0.1" else "localhost"
    assertEquals(0, jar.loadForRequest(server.web.url("/").newBuilder().host(other).build()).size)
  }

  @Test
  fun `a failure or a redirect is never stored`() {
    val client = galleryHttpClient(ClientIdentity("1", "m"), log).newBuilder().cache(okhttp3.Cache(folder.newFolder(), 1_000_000)).build()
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
        override fun chain(alias: String): Array<X509Certificate> = arrayOf(ofUser.certificate, root.certificate)
        override fun key(alias: String): PrivateKey = ofUser.keyPair.private
      },
      clientSide.trustManager,
    )
    val client = galleryHttpClient(ClientIdentity("1", "m"), log, tls = tls)
    val discovery = Discovery(client) { emptyList() }
    val address = ServerAddress.parse("https://localhost:${secure.web.port}")!!
    val without = runBlocking { discovery.resolve(address) }
    assertTrue("$without", without == Discovered.Handshake || without == Discovered.Unreachable)
    assertEquals("the server saw nothing", 0, secure.requests.size)
    alias = "mine"
    tls.reload()
    client.connectionPool.evictAll()
    assertEquals(Discovered.Found(secure.web.url("/api").newBuilder().host("localhost").build()), runBlocking { discovery.resolve(address) })
    assertEquals("CN=alice", (secure.requests.first().handshake!!.peerCertificates.first() as X509Certificate).subjectX500Principal.name)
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
    val stored = StoredNetwork("https://photos.test", listOf(CustomHeader("X-Key", "hush")), ClientCertificate("mine", true), LogLevel.Debug)
    runBlocking { settings().update { stored } }
    assertEquals(stored, settings().state.value)
    assertFalse("hush" in file.readText())
    assertFalse("hush" in "$stored${stored.headers}" || "photos.test" in "$stored")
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
