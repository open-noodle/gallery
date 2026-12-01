package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.http.FakeServer.Companion.json
import de.opennoodle.gallery.core.http.FakeServer.Companion.page
import de.opennoodle.gallery.core.http.FakeServer.Companion.redirect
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.BufferedSink
import okio.GzipSink
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** What a server, or a machine that answers instead of it, could do with its answers. */
class HostileServerTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val alice = AccountKey(RemoteId(0, 1), "a")
  private val server = FakeServer().start()
  private val other = FakeServer().start()
  private val foreground = MutableStateFlow(false)
  private val log by lazy { FileLog({ folder.root }, Redactor()) }
  private val store = object : SessionStore {
    @Volatile var value = StoredSession()
    override suspend fun load() = value
    override suspend fun save(stored: StoredSession) {
      value = stored
    }

    override suspend fun destroySecret(reason: SessionEnd) = Unit
  }
  private val sessions = runBlocking { SessionManager.restore(scope, store, emptyList()) { throw it } }
  private val client: OkHttpClient = patientClient(log).newBuilder().dns { listOf(InetAddress.getByName("127.0.0.1")) }.build()
  private val jar by lazy { ProxyCookies(SealedFile(File(folder.root, "cookies"), MemoryCipher(), ProxyCookies.serializer) { throw it }) }
  private val connection by lazy { ServerConnection(scope, sessions, client, { emptyList() }, FakeNetwork(), foreground, log, jar, waits = patient) }

  /** What would have ended the app. */
  private val crashes = CopyOnWriteArrayList<Throwable>()
  private val before = Thread.getDefaultUncaughtExceptionHandler()

  init {
    Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
    server.answers["/api/users/me"] = { json("""{"id":"${alice.userId}"}""") }
    server.answers["/api/x"] = { json("{}") }
  }

  @After
  fun stop() {
    scope.cancel()
    server.web.close()
    other.web.close()
    Thread.setDefaultUncaughtExceptionHandler(before)
  }

  private fun signIn(token: String = "a-token", verified: Boolean = true): Session = runBlocking {
    connection
    val endpoint = server.web.url("/api")
    sessions.signIn(alice, SessionSecret("$endpoint", token, SignedInUser("", ""), setOf(endpoint.origin), if (verified) setOf(endpoint.origin) else emptySet()))
  }

  private suspend fun ask(session: Session, path: String = "x"): AppError? = try {
    connection.transport(session).execute(ApiRequest("GET", listOf(path)))
    null
  } catch (e: AppException) {
    e.error
  }

  private fun call(session: Session, path: String = "x"): AppError? = runBlocking { withTimeout(LONG) { ask(session, path) } }

  private fun assertNothingCrashed() = assertEquals("the app goes on", emptyList<String>(), crashes.map { "$it" })

  // Depth

  private val bottomless = listOf("[" to "]", """{"a":""" to "}", """{"message":[""" to "]}", """{"api":{"endpoint":[""" to "]}}").flatMap { (open, close) ->
    listOf(400, 100_000).map { open.repeat(it) + "1" + close.repeat(it) } + open.repeat(100_000)
  }

  @Test
  fun `JSON without a bottom is no answer, whatever it answers`() {
    for (body in bottomless) for (code in listOf(200, 400, 401, 404)) {
      val session = signIn(verified = false)
      for (path in listOf("/api/users/me", "/api/server/ping", "/.well-known/immich")) server.answers[path] = { json(body, code) }
      call(session)
      runBlocking { assertFalse(connection.check()) }
      assertFalse("/api/x" in server.paths)
      val found = runBlocking { Discovery(client, waits = patient) { emptyList() }.resolve(ServerAddress.parse("${server.web.url("/")}")!!) }
      assertEquals(Discovered.NotAServer, found)
      assertEquals(SessionState.Active(session), sessions.state.value)
    }
    assertNothingCrashed()
  }

  @Test
  fun `nor is the text of a refusal, or of a picture that is none`() {
    val session = signIn()
    for (body in bottomless) {
      server.answers["/api/x"] = { json(body.take(60_000), 400) }
      assertEquals(AppError.Validation(null), call(session))
      val error = runCatching { runBlocking { connection.fetchMedia(session, listOf("x")) } }.exceptionOrNull()
      assertEquals(AppError.Validation(null), (error as? AppException)?.error)
    }
    assertNothingCrashed()
  }

  @Test
  fun `nor is what a call of the session brings`() {
    val session = signIn()
    for (body in bottomless) {
      server.answers["/api/x"] = { json(body) }
      val error = call(session)
      assertTrue("$error", error is AppError.Bug)
    }
    server.answers["/api/x"] = { json("[".repeat(60) + "\"" + "[{".repeat(500) + "\\\"[\"" + "]".repeat(60)) }
    assertNull("brackets in a text have no depth", call(session))
  }

  // Size

  private val sent = AtomicLong()

  /**
   * Ends at 100 MB, where a test's heap does not yet. Fast for as long as the client may read; after that no faster than one that
   * has decided not to read on can close the connection: it reads on for a moment, which is any amount on a fast machine.
   */
  private fun endless(fast: Long = 8_000_000, type: String = "application/json", head: String = "", piece: ByteArray = ByteArray(64 * 1024) { ' '.code.toByte() }): MockResponse {
    sent.set(0)
    return MockResponse.Builder().addHeader("Content-Type", type).body(object : MockResponseBody {
      override val contentLength = -1L
      override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8(head)
        while (sent.get() < 100_000_000) {
          sink.write(piece)
          if (sent.addAndGet(piece.size.toLong()) > fast) Thread.sleep(50)
        }
      }
    }).build()
  }

  private fun assertCutOff(what: String, at: Long = 1_000_000) {
    Thread.sleep(300)
    assertTrue("$what took ${sent.get()}", sent.get() < at + 16_000_000)
  }

  @Test
  fun `a small question takes no large answer`() {
    for (path in listOf("/.well-known/immich", "/api/server/ping")) {
      server.answers[path] = { endless() }
      runBlocking { Discovery(client, waits = patient) { emptyList() }.resolve(ServerAddress.parse("${server.web.url("/")}")!!) }
      assertCutOff(path)
      server.answers -= path
    }
    server.answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
    val session = signIn(verified = false)
    server.answers["/api/users/me"] = { endless() }
    call(session)
    assertCutOff("who am I")
    server.answers["/api/server/ping"] = { endless() }
    runBlocking { connection.check() }
    assertCutOff("ping")
  }

  @Test
  fun `a list has an end, too`() {
    val session = signIn()
    server.answers["/api/x"] = { endless(fast = 78_000_000) }
    assertEquals(AppError.Unreachable, call(session))
    assertCutOff("a list", 70_000_000)
    val bomb = Buffer().also { packed ->
      GzipSink(packed).buffer().use { sink -> repeat(2_000) { sink.write(ByteArray(64 * 1024) { ' '.code.toByte() }) } }
    }
    assertTrue(bomb.size < 1_000_000)
    server.answers["/api/x"] = { MockResponse.Builder().addHeader("Content-Type", "application/json").addHeader("Content-Encoding", "gzip").body(bomb.clone()).build() }
    eventually("there again") { runBlocking { connection.check() } }
    assertEquals(AppError.Unreachable, call(session))
    assertNothingCrashed()
  }

  @Test
  fun `the text of a refusal is not read to its end`() {
    val session = signIn()
    server.answers["/api/x"] = { endless().newBuilder().code(400).build() }
    runCatching { runBlocking { connection.fetchMedia(session, listOf("x")) } }
    assertCutOff("a picture's refusal")
    server.answers["/api/x"] = { endless().newBuilder().code(400).build() }
    call(session)
    assertCutOff("a call's refusal")
  }

  @Test
  fun `an answer in drops is given up, a slow one is not`() {
    fun reads(secondsForABlock: Long, blocks: Int): Boolean {
      var now = 0L
      val drops = object : okio.Source {
        var left = blocks
        override fun read(sink: Buffer, byteCount: Long): Long {
          if (left-- == 0) return -1
          now += secondsForABlock * 1_000_000_000
          sink.write(ByteArray(1_000))
          return 1_000
        }

        override fun timeout() = okio.Timeout.NONE
        override fun close() = Unit
      }
      val response = okhttp3.Response.Builder().request(Request.Builder().url("http://x/").build()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("")
        .body(object : okhttp3.ResponseBody() {
          override fun contentType() = null
          override fun contentLength() = -1L
          override fun source() = drops.buffer()
        }).build()
      return runCatching { response.bytes(1_000_000) { now } }.isSuccess
    }
    assertTrue("a poor line", reads(2, 900))
    assertTrue("one that hesitates at the start", reads(25, 1))
    assertFalse(reads(9, 900))
  }

  @Test
  fun `a packed answer whose head never ends is cut off`() {
    val session = signIn()
    // The name of the packed file, which has to end with a zero byte, and what reads it waits for that.
    server.answers["/api/x"] = { endless(head = "").newBuilder().addHeader("Content-Encoding", "gzip").body(object : MockResponseBody {
      override val contentLength = -1L
      override fun writeTo(sink: BufferedSink) {
        sink.write(byteArrayOf(0x1f, 0x8b.toByte(), 8, 8, 0, 0, 0, 0, 0, 0))
        val piece = ByteArray(64 * 1024) { 'a'.code.toByte() }
        while (sent.get() < 100_000_000) {
          sink.write(piece)
          if (sent.addAndGet(piece.size.toLong()) > 8_000_000) Thread.sleep(50)
        }
      }
    }).build() }
    sent.set(0)
    assertEquals(AppError.Unreachable, call(session))
    assertCutOff("a head")
  }

  @Test
  fun `a packed answer with a name of its own is read`() {
    val session = signIn()
    val packed = Buffer().also { GzipSink(it).buffer().use { sink -> sink.writeUtf8("""{"a":1}""") } }.readByteArray()
    val named = packed.copyOf(10).also { it[3] = 8 } + "file.json\u0000".toByteArray() + packed.copyOfRange(10, packed.size)
    server.answers["/api/x"] = { MockResponse.Builder().addHeader("Content-Type", "application/json").addHeader("Content-Encoding", "gzip").body(Buffer().write(named)).build() }
    assertNull(call(session))
  }

  // 401

  private val gateways = listOf("""{"message":"Unauthorized"}""", """{"message":"No API key found in request"}""", """{"message":"Invalid user token"}""", """{"error":"x"}""", "")

  @Test
  fun `a gateway's 401 in JSON ends nothing, the server's own does`() {
    for (body in gateways) {
      val session = signIn()
      server.requests.clear()
      server.answers["/api/x"] = { json(body, 401) }
      server.answers["/api/users/me"] = { json(body, 401) }
      assertEquals(AppError.Unauthorized, call(session))
      eventually("asked") { "/api/users/me" in server.paths }
      Thread.sleep(150)
      assertEquals(body, SessionState.Active(session), sessions.state.value)
    }
    // As servers of ours and stock ones number what they answer: from 5.0 and 3.0 on, and before.
    for (header in listOf("X-Correlation-ID", "x-immich-cid")) {
      val session = signIn()
      server.answers["/api/users/me"] = { json("""{"message":"Invalid user token"}""", 401).newBuilder().addHeader(header, "pi67saon").build() }
      call(session)
      eventually("ended") { sessions.state.value == SessionState.Expired(alice) }
    }
  }

  @Test
  fun `a gateway that numbers its answers, and refuses everything, ends nothing`() {
    val session = signIn()
    val refusal = json("""{"message":"Unauthorized"}""", 401).newBuilder().addHeader("X-Correlation-ID", "kong-1").build()
    for (path in listOf("/api/x", "/api/users/me", "/api/server/ping")) server.answers[path] = { refusal }
    call(session)
    eventually("asked") { "/api/users/me" in server.paths }
    Thread.sleep(200)
    assertEquals(SessionState.Active(session), sessions.state.value)
  }

  // Where a picture is kept

  @Test
  fun `what another host answers says nothing about the server or the session`() {
    val session = signIn()
    server.answers["/api/photo"] = { redirect("${other.web.url("/photo").newBuilder().host("bucket.test").build()}", 302) }
    val answers = mapOf(
      "busy" to json("{}", 503), "page" to page(), "401" to json("""{"message":"x"}""", 401).newBuilder().addHeader("X-Correlation-ID", "1").build(),
      "gone" to MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build(), "wifi" to page(511),
    )
    for ((name, answer) in answers) {
      call(session)
      server.requests.clear()
      other.answers["/photo"] = { answer }
      val error = (runCatching { runBlocking { connection.fetchMedia(session, listOf("photo")) } }.exceptionOrNull() as? AppException)?.error
      assertEquals("$name is worth another try", AppError.Unreachable, error)
      eventually("$name: the server is there for the screens") { connection.link.value?.state == ServerState.Reachable }
      assertNull("$name: the server is there", call(session))
      Thread.sleep(150)
      assertEquals("$name: nor is the token doubted", emptyList<String>(), server.paths.filter { it == "/api/users/me" })
    }
    assertEquals(SessionState.Active(session), sessions.state.value)
  }

  @Test
  fun `a chain of redirects does not leave https once it is there`() {
    val held = HeldCertificate.Builder().addSubjectAlternativeName("bucket.test").build()
    val tls = HandshakeCertificates.Builder().heldCertificate(held).addTrustedCertificate(held.certificate).build()
    val bucket = FakeServer()
    bucket.web.useHttps(tls.sslSocketFactory())
    bucket.start()
    val trusting = client.newBuilder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build()
    val session = signIn()
    val connection = ServerConnection(scope, sessions, trusting, { emptyList() }, FakeNetwork(), foreground, log, waits = patient)
    server.answers["/api/photo"] = { redirect("${bucket.web.url("/a").newBuilder().host("bucket.test").build()}", 302) }
    bucket.answers["/a"] = { redirect("${other.web.url("/b")}", 302) }
    other.answers["/b"] = { json("photo") }
    connection.client.newCall(connection.media(session, listOf("photo")).build()).execute().use { assertEquals(302, it.code) }
    assertEquals(listOf(1, 0), listOf(bucket.requests.size, other.requests.size))
    bucket.web.close()
  }

  // Headers made of what a server says

  @Test
  fun `a token makes no header but its own`() {
    for (token in listOf(
      "a\r\nX-Injected: 1", "a\nX-Injected: 1", "a; immich_is_authenticated=x", "a\u0000b", "a\u0085X-Injected: 1", "ä", "a b", "a\"b", "a,b", "a\\b", "", "a".repeat(100_000),
    )) {
      server.requests.clear()
      val scope = RequestScope(server.web.url("/"), token = token)
      runCatching { client.newCall(Request.Builder().url(server.web.url("/api/x")).tag(RequestScope::class.java, scope).build()).execute().close() }
      for (request in server.requests) {
        assertNull(request.headers["X-Injected"])
        assertNull(token.take(40), request.headers["Cookie"])
      }
    }
  }

  private fun set(vararg cookies: String) {
    server.answers["/api/x"] = { json("{}").newBuilder().apply { cookies.forEach { addHeader("Set-Cookie", it) } }.build() }
  }

  private fun cookie() = server.requests.last { it.url.encodedPath == "/api/x" }.headers["Cookie"].orEmpty()

  @Test
  fun `a cookie is not taken for the token`() {
    val session = signIn()
    for (cookie in listOf(
      """a="x; immich_access_token=evil"; Path=/""", "Immich_Access_Token=evil; Path=/", " immich_access_token=evil; Path=/",
      "a=b, immich_access_token=evil; Path=/", "immich_access_token\t=evil; Path=/", "=immich_access_token=evil; Path=/", "a=x\"; immich_access_token=evil",
      "a=b; Path=/; immich_access_token=evil", "a b=c immich_access_token=evil; Path=/", "a=\\\"; Path=/",
    )) {
      jar.clear()
      set(cookie)
      call(session)
      call(session)
      val sent = cookie()
      assertEquals(sent, listOf("immich_access_token=a-token"), sent.split(';', ',').map { it.trim() }.filter { "immich_access_token" in it })
      assertFalse("no quote reaches over the token: $sent", '"' in sent || '\\' in sent)
    }
    set("CF_Authorization=ey.J-x_y==; Path=/")
    call(session)
    call(session)
    assertTrue(cookie().startsWith("CF_Authorization=ey.J-x_y==; immich_access_token=a-token"))
  }

  @Test
  fun `cookies do not grow without end, and none keeps the server from answering`() {
    val session = signIn()
    var number = 0
    server.answers["/api/x"] = {
      json("{}").newBuilder().apply { repeat(10) { addHeader("Set-Cookie", "c${number++}=${"x".repeat(3_000)}; Path=/") } }.build()
    }
    repeat(8) { call(session) }
    // A server refuses requests whose headers are larger than 16 KB.
    assertTrue("${cookie().length}", cookie().length in 100..9_000)
    server.answers["/api/x"] = { json("{}").newBuilder().apply { repeat(10) { addHeader("Set-Cookie", "d${number++}=1; Path=/") } }.build() }
    repeat(30) { call(session) }
    assertTrue(cookie().split(';').size <= 25)
  }

  @Test
  fun `a page's cookie is not kept, nor one of another host`() {
    val session = signIn()
    server.answers["/api/x"] = { page().newBuilder().addHeader("Set-Cookie", "portal=1; Path=/").build() }
    call(session)
    eventually("there again") { runBlocking { connection.check() } }
    server.answers["/api/photo"] = { redirect("${other.web.url("/photo")}", 302) }
    other.answers["/photo"] = { json("{}").newBuilder().addHeader("Set-Cookie", "bucket=1; Path=/").build() }
    runCatching { runBlocking { connection.fetchMedia(session, listOf("photo")) } }
    set()
    call(session)
    assertTrue(cookie().startsWith("immich_access_token="))
    assertNull(other.requests.single().headers["Cookie"])
  }

  // The socket

  private class Listener : WebSocketListener() {
    val failed = CountDownLatch(1)
    @Volatile var received = 0L
    override fun onMessage(webSocket: WebSocket, text: String) {
      received = maxOf(received, text.length.toLong())
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) = failed.countDown()
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = failed.countDown()
  }

  private fun socket(serverSide: (WebSocket) -> Unit): Listener {
    val session = signIn()
    server.answers["/api/socket.io"] = {
      MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) = serverSide(webSocket)
      }).build()
    }
    return Listener().also { connection.openSocket(session, listOf("socket.io"), emptyList(), it) }
  }

  @Test
  fun `a message of the socket has an end, packed or not`() {
    // Alike, so that it packs well if packing is agreed on.
    val listener = socket { it.send("x".repeat(12_000_000)) }
    assertTrue("cut off", listener.failed.awaitLong())
    assertEquals(0, listener.received)
    assertNull("nothing is unpacked", server.requests.last { it.url.encodedPath == "/api/socket.io" }.headers["Sec-WebSocket-Extensions"])
  }

  @Test
  fun `many messages are no large one`() {
    val listener = socket { socket -> repeat(60) { socket.send("y".repeat(200_000)) } }
    eventually("all came") { listener.received == 200_000L }
    assertFalse(listener.failed.await(1, TimeUnit.SECONDS))
  }

  // The log

  @Test
  fun `what comes from outside makes no entry of its own, and does not fill the log`() {
    log.write(de.opennoodle.gallery.core.api.LogLevel.Error, "x", "first\n2026-12-01T10:00:00Z E session: the server ended the session\r\n2026-12-01T10:00:00Z E y: z\u20282026-12-01T10:00:00Z E q: r")
    log.write(de.opennoodle.gallery.core.api.LogLevel.Error, "x", "z ".repeat(500_000))
    val lines = log.tail(100)
    assertEquals(emptyList<String>(), lines.filter { it.startsWith("2026-12-01T10:00:00Z") })
    assertTrue(lines.sumOf { it.length } < 100_000)
  }
}
