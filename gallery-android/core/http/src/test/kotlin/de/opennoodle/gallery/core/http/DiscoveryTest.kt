package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.http.FakeServer.Companion.json
import de.opennoodle.gallery.core.http.FakeServer.Companion.page
import de.opennoodle.gallery.core.http.FakeServer.Companion.redirect
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What `mobile/test/services/api.service_test.dart` (v4.0) and `auth.service_test.dart` (validateServerUrl) check, and more. */
class DiscoveryTest {
  @get:Rule val folder = TemporaryFolder()

  private val server = FakeServer().start()
  private val other = FakeServer().start()
  private val client = patientClient(FileLog({ folder.root }, Redactor()))
  private var headers = listOf<CustomHeader>()
  private val discovery = Discovery(client, waits = patient) { headers }

  @After
  fun stop() {
    server.web.close()
    other.web.close()
  }

  private fun resolve(url: HttpUrl) = runBlocking { discovery.resolve(ServerAddress(url)) }

  private fun FakeServer.url(path: String) = web.url(path)

  @Test
  fun `the api is found without a well-known file, with one, and when it was typed`() {
    assertEquals(Discovered.Found(server.url("/api")), resolve(server.url("/")))
    assertEquals(Discovered.Found(server.url("/api")), resolve(server.url("/api")))
    server.answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"/api"}}""") }
    assertEquals(Discovered.Found(server.url("/api")), resolve(server.url("/")))
  }

  @Test
  fun `a well-known file may name a path of the server`() {
    server.answers.remove("/api/server/ping")
    server.answers["/photos/api/server/ping"] = { json("""{"res":"pong"}""") }
    server.answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"/photos/api"}}""") }
    assertEquals(Discovered.Found(server.url("/photos/api")), resolve(server.url("/")))
  }

  @Test
  fun `another server in a well-known file is the user's to confirm, and is told nothing`() {
    headers = listOf(CustomHeader("X-Secret", "s"))
    server.answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"http://x:y@${other.web.hostName}:${other.web.port}/api"}}""") }
    assertEquals(Discovered.Elsewhere(other.url("/api")), resolve(server.url("/").newBuilder().username("me").password("pw").build()))
    assertEquals(listOf("/api/server/ping"), other.paths)
    val asked = other.requests.single().headers
    assertEquals(listOf(null, null, null), listOf("X-Secret", "Authorization", "Cookie").map { asked[it] })
    other.answers.remove("/api/server/ping")
    assertEquals("nor is it offered when it is none", Discovered.NotAServer, resolve(server.url("/")))
  }

  @Test
  fun `a server with https never sends to one without`() {
    val secure = FakeServer()
    val held = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    val tls = HandshakeCertificates.Builder().heldCertificate(held).addTrustedCertificate(held.certificate).build()
    secure.web.useHttps(tls.sslSocketFactory())
    secure.start()
    val trusting = client.newBuilder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build()
    fun found() = runBlocking {
      Discovery(trusting, waits = patient) { headers }.resolve(ServerAddress(secure.web.url("/").newBuilder().host("localhost").username("u").password("p").build()))
    }
    secure.answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"${other.url("/api")}"}}""") }
    assertTrue("it is asked itself", found() is Discovered.Found)
    secure.answers["/.well-known/immich"] = { redirect("${other.url("/.well-known/immich")}") }
    assertEquals(Discovered.NotAServer, found())
    assertEquals(emptyList<String>(), other.paths)
    secure.web.close()
  }

  @Test
  fun `a proxy's password goes to its own server, and stays with it`() {
    server.answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"/api"}}""") }
    val found = resolve(server.url("/").newBuilder().username("me").password("pw").build()) as Discovered.Found
    assertEquals(listOf("me", "pw"), listOf(found.endpoint.username, found.endpoint.password))
    assertTrue(server.requests.all { it.headers["Authorization"] == "Basic bWU6cHc=" })
  }

  @Test
  fun `custom headers are on every request of the search`() {
    headers = listOf(CustomHeader("CF-Access-Client-Id", "abc"))
    server.answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"/api"}}""") }
    resolve(server.url("/"))
    assertEquals(listOf("abc", "abc"), server.requests.map { it.headers["CF-Access-Client-Id"] })
  }

  @Test
  fun `http becomes https when the server sends to the same address over https`() {
    val secure = FakeServer()
    val held = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    val tls = HandshakeCertificates.Builder().heldCertificate(held).addTrustedCertificate(held.certificate).build()
    secure.web.useHttps(tls.sslSocketFactory())
    secure.start()
    val trusting = client.newBuilder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build()
    // Plain http on the port of the secure server is what a redirect on ports 80 and 443 looks like to the client.
    val front = FakeServer().start()
    front.answers["/.well-known/immich"] = { redirect("https://localhost:${front.web.port}/.well-known/immich") }
    val toSecure = trusting.newBuilder().addInterceptor { chain ->
      val url = chain.request().url
      val target = if (url.isHttps) url.newBuilder().port(secure.web.port).build() else url
      chain.proceed(chain.request().newBuilder().url(target).build())
    }.build()
    val found = runBlocking { Discovery(toSecure, waits = patient) { emptyList() }.resolve(ServerAddress.parse("http://localhost:${front.web.port}")!!) }
    assertEquals(Discovered.Found(front.url("/api").newBuilder().scheme("https").host("localhost").build()), found)
    assertEquals(listOf("/.well-known/immich", "/api/server/ping"), secure.paths)
    front.web.close()
    secure.web.close()
  }

  @Test
  fun `a redirect to another server is reported, and nothing is sent there`() {
    headers = listOf(CustomHeader("X-Secret", "s"))
    server.answers["/.well-known/immich"] = { redirect("${other.url("/.well-known/immich")}") }
    assertEquals(Discovered.Elsewhere(other.url("/.well-known/immich")), resolve(server.url("/")))
    assertEquals(emptyList<String>(), other.paths)
    server.answers.remove("/.well-known/immich")
    server.answers["/api/server/ping"] = { redirect("${other.url("/login")}", 302) }
    assertEquals(Discovered.Elsewhere(other.url("/login")), resolve(server.url("/")))
    assertEquals(emptyList<String>(), other.paths)
  }

  @Test
  fun `a captive portal's page is not a server, for either question`() {
    server.answers["/.well-known/immich"] = { page() }
    server.answers["/api/server/ping"] = { page() }
    assertEquals(Discovered.NotAServer, resolve(server.url("/")))
    server.answers["/api/server/ping"] = { json("""{"res":"hello"}""") }
    assertEquals(Discovered.NotAServer, resolve(server.url("/")))
    server.answers["/api/server/ping"] = { json("\"pong\"") }
    assertEquals(Discovered.NotAServer, resolve(server.url("/")))
  }

  @Test
  fun `a server that is down, or whose proxy says so, is unreachable`() {
    server.answers["/api/server/ping"] = { json("{}", 502) }
    assertEquals(Discovered.Unreachable, resolve(server.url("/")))
    val gone = server.url("/")
    server.web.close()
    assertEquals(Discovered.Unreachable, resolve(gone))
  }

  @Test
  fun `a certificate nobody vouches for is named as such`() {
    val secure = FakeServer()
    val held = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    secure.web.useHttps(HandshakeCertificates.Builder().heldCertificate(held).build().sslSocketFactory())
    secure.start()
    assertEquals(Discovered.Handshake, resolve(secure.web.url("/")))
    secure.web.close()
  }

  /** Fails every https request the way [failure] says, and keeps what went out. */
  private fun failingHttps(failure: () -> java.io.IOException, sent: MutableList<HttpUrl> = mutableListOf()) = client.newBuilder().addInterceptor { chain ->
    sent += chain.request().url
    if (chain.request().url.isHttps) throw failure() else chain.proceed(chain.request())
  }.build()

  private fun resolveTyped(text: String, with: okhttp3.OkHttpClient = client, waits: ServerWaits = patient) =
    runBlocking { Discovery(with, waits = waits) { headers }.resolve(ServerAddress.parse(text)!!) }

  private val typed get() = "${server.web.hostName}:${server.web.port}"

  /**
   * Given a server with plain http only, when its address is typed without a scheme, then https is tried first and fails, and
   * the server is found over http, for the sign-in form to warn about. (iOS: `anAddressTypedWithoutASchemeIsTriedOverHTTPWhenHTTPSFails`.)
   * A plain server may refuse the handshake or never answer it: either way the deadline passes and http is next.
   */
  @Test
  fun `an address typed without a scheme is found over http, on the port typed`() {
    val found = resolveTyped(typed, waits = ServerWaits(discovery = 1_000))
    assertEquals(Discovered.Found(server.url("/api")), found)
    assertTrue(!(found as Discovered.Found).endpoint.isHttps)
  }

  @Test
  fun `http is tried when the https handshake fails, or https cannot be reached`() {
    for (failure in listOf({ javax.net.ssl.SSLHandshakeException("not tls") }, { java.net.ConnectException("refused") }, { java.net.SocketTimeoutException("timeout") })) {
      assertEquals("${failure()}", Discovered.Found(server.url("/api")), resolveTyped(typed, failingHttps(failure)))
    }
  }

  @Test
  fun `with https typed, or a user name or password, plain http is never tried`() {
    for (text in listOf("https://$typed", "me:pw@$typed", "me@$typed")) {
      val sent = mutableListOf<HttpUrl>()
      assertEquals(text, Discovered.Unreachable, resolveTyped(text, failingHttps({ java.net.ConnectException("refused") }, sent)))
      assertTrue(text, sent.isNotEmpty() && sent.all { it.isHttps })
    }
    assertEquals("neither reached the plain server", emptyList<String>(), server.paths)
  }

  @Test
  fun `when plain http finds no server either, the https failure is what is reported`() {
    server.answers.remove("/api/server/ping")
    assertEquals(Discovered.Handshake, resolveTyped(typed, failingHttps({ javax.net.ssl.SSLHandshakeException("not tls") })))
    server.answers["/api/server/ping"] = { page() }
    assertEquals("a page over http is no server", Discovered.Unreachable, resolveTyped(typed, failingHttps({ java.net.ConnectException("refused") })))
    server.web.close()
    assertEquals("nothing there at all", Discovered.Handshake, resolveTyped(typed, failingHttps({ javax.net.ssl.SSLHandshakeException("not tls") })))
  }

  /** What is offered over http on another server stays the user's to confirm, as it is when typed with http. */
  @Test
  fun `a redirect found over http is reported as it is for an address typed with http`() {
    server.answers["/.well-known/immich"] = { redirect("${other.url("/")}") }
    assertEquals(Discovered.Elsewhere(other.url("/")), resolveTyped(typed, failingHttps({ java.net.ConnectException("refused") })))
  }

  @Test
  fun `a server that trickles is given up after five seconds`() {
    assertEquals(5_000, ServerWaits().discovery)
    // All of it would take half a minute.
    server.answers["/.well-known/immich"] = { FakeServer.trickle("""{"api":{"endpoint":"/api"}}""") }
    val found = runBlocking { Discovery(client, waits = ServerWaits(discovery = 300)) { headers }.resolve(ServerAddress(server.url("/"))) }
    assertEquals(Discovered.Unreachable, found)
  }

  /**
   * What a search says about itself (#1456). It asks up to three questions and returns one of four words, so a report of
   * "unreachable after 5 s" cannot be told from a server that is down, a deadline we set ourselves, or the https question
   * a scheme-less address spends first. These say which question, on which address, and why it failed.
   */
  @Test
  fun `a search says which question it asked, on which address, and what came back`() {
    val said = mutableListOf<String>()
    val trace = Discovery(client, waits = patient, trace = { said += it }, headers = { headers })

    server.answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"/api"}}""") }
    // Typed with a scheme: one question, one line.
    runBlocking { trace.resolve(ServerAddress.parse("http://${server.web.hostName}:${server.web.port}")!!) }
    assertTrue(said.toString(), said.single().startsWith("resolve ") && "Found" in said.single() && "http" in said.single())

    // A scheme-less address asks https first and plain http after, and the line has to show that it did.
    said.clear()
    val both = ServerAddress.parse("${server.web.hostName}:${server.web.port}")!!
    val found = runBlocking { trace.resolve(both) }
    assertEquals(Discovered.Found(server.url("/api")), found)
    // The https question failed and is named, then the whole search says plain http found it after that failure.
    // Which failure it was depends on the port (a refused connect, or a handshake this server does not do), so the line
    // is read for what it says rather than for one branch: both are named, and the search names the one it fell through.
    assertTrue(said.toString(), said.any { "failed" in it && "https" in it })
    val whole = said.single { it.startsWith("resolve ") }
    assertTrue(whole, "http after " in whole && "Found" in whole)
  }

  @Test
  fun `a failure says why, not only that it was unreachable`() {
    val said = mutableListOf<String>()
    val trace = Discovery(client, waits = patient, trace = { said += it }, headers = { headers })
    server.answers["/.well-known/immich"] = { FakeServer.silent }

    val found = runBlocking { trace.resolve(ServerAddress(server.url("/"))) }
    assertEquals(Discovered.Unreachable, found)
    // One line per failed question, then the line for the whole search: which question, and what it cost.
    val failed = said.filter { "failed" in it }
    val whole = said.single { it.startsWith("resolve ") }
    // The two things `Unreachable` alone does not carry: the address the question went to, and the reason.
    assertTrue(failed.toString(), failed.single().contains(server.web.hostName))
    assertTrue(failed.toString(), failed.single().let { "Timeout" in it || "Canceled" in it || "Socket closed" in it })
    // And the whole search, so a reader can see it was one question and not three.
    assertTrue(whole, "Unreachable" in whole && "https" in whole)
  }

  /** The lines go to a file a user may post, so nothing of the address may survive. */
  @Test
  fun `what a search says is redacted like every other line`() {
    val log = FileLog({ folder.root }, Redactor())
    val traced = Discovery(patientClient(log), waits = patient, headers = { headers }, trace = Trace.to(log))
    server.answers["/.well-known/immich"] = { FakeServer.silent }
    runBlocking { traced.resolve(ServerAddress.parse("me:hunter2@${server.web.hostName}:${server.web.port}")!!) }

    val text = log.tail(50).joinToString("\n")
    assertTrue(text, "discover" in text)
    for (secret in listOf("hunter2", server.web.hostName, "${server.web.port}")) assertFalse("$secret in $text", secret in text)
  }
}
