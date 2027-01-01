package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.TimeUnit

class HttpTransportTest {
  @get:Rule val folder = TemporaryFolder()

  private val server = MockWebServer()
  private lateinit var log: FileLog
  private lateinit var client: OkHttpClient
  private lateinit var transport: HttpTransport
  private var endpoint: HttpUrl? = null

  @Before
  fun start() {
    server.start()
    endpoint = server.url("/api")
    log = FileLog({ folder.root }, Redactor())
    client = galleryHttpClient(ClientIdentity("0.1.0", "SM-A525F"), log).newBuilder().readTimeout(Duration.ofMillis(LONG)).connectTimeout(Duration.ofMillis(LONG)).build()
    transport = HttpTransport(client, { endpoint })
  }

  @After
  fun stop() = server.close()

  private fun answer(code: Int, body: String = "{}") = server.enqueue(MockResponse.Builder().code(code).body(body).build())

  private fun error(request: ApiRequest = ApiRequest("GET", listOf("x"))): AppError = runBlocking {
    try {
      transport.execute(request)
      throw AssertionError("no error")
    } catch (e: AppException) {
      e.error
    }
  }

  @Test
  fun `every request says it is Gallery`() = runBlocking {
    answer(200, "ok")
    assertEquals("ok", transport.execute(ApiRequest("GET", listOf("server", "ping"))))
    val headers = server.takeRequest().headers
    assertEquals("0.1.0", headers["x-gallery-app"])
    assertEquals("immich-android/0.1.0", headers["User-Agent"])
    assertEquals("SM-A525F", headers["deviceModel"])
    assertEquals("Android", headers["deviceType"])
  }

  @Test
  fun `no redirect is followed, with a body or without`() {
    for ((method, code) in listOf("GET" to 302, "POST" to 307, "PUT" to 308, "POST" to 301, "GET" to 303)) {
      server.enqueue(MockResponse.Builder().code(code).addHeader("Location", "/api/elsewhere").build())
      assertEquals(AppError.Unreachable, error(ApiRequest(method, listOf("x"), body = if (method == "GET") null else "{}")))
    }
    assertEquals(5, server.requestCount)
  }

  @Test
  fun `a device name that is no header value is still sent`() {
    assertEquals("Unknown", ClientIdentity("1", "测试").headers.toMap()["deviceModel"])
    assertEquals("Xperia 1", ClientIdentity("1", "Xperia™ 1").headers.toMap()["deviceModel"])
  }

  @Test
  fun `path, query and body are sent as given`() = runBlocking {
    answer(201, "[]")
    transport.execute(ApiRequest("POST", listOf("a b", "c/d"), listOf("q" to "x&y", "n" to null, "l" to listOf(1, 2)), "{\"a\":1}"))
    val request = server.takeRequest()
    assertEquals("POST /api/a%20b/c%2Fd?q=x%26y&l=1&l=2", "${request.method} ${request.target}")
    assertEquals("{\"a\":1}", request.body?.utf8())
    assertTrue(request.headers["Content-Type"]!!.startsWith("application/json"))
  }

  @Test
  fun `a POST without a body is sent, and a GET has none`() = runBlocking {
    answer(204, "")
    transport.execute(ApiRequest("POST", listOf("x")))
    assertNull(server.takeRequest().headers["Content-Type"])
  }

  @Test
  fun `answers become errors a screen can name`() {
    for ((code, body, expected) in listOf(
      Triple(401, "", AppError.Unauthorized),
      Triple(403, "{}", AppError.Forbidden),
      Triple(403, """{"message":"No","code":"another"}""", AppError.Forbidden),
      Triple(403, """{"message":"No","code":"cross_owner_merge_blocked"}""", AppError.Validation("cross_owner_merge_blocked")),
      Triple(409, """{"message":"Sure?","code":"cross_owner_merge_confirmation_required"}""", AppError.Validation("cross_owner_merge_confirmation_required")),
      Triple(404, """{"message":"Not found or no album.read access"}""", AppError.Gone),
      Triple(404, """{"message":"Cannot GET /api/x"}""", AppError.Unsupported),
      Triple(410, "", AppError.Gone),
      Triple(400, """{"message":"Quota has been exceeded!"}""", AppError.Quota),
      Triple(507, "", AppError.Quota),
      Triple(400, """{"message":["a must be a UUID","b is missing"]}""", AppError.Validation("a must be a UUID\nb is missing")),
      Triple(413, "<html>too large</html>", AppError.Validation(null)),
      Triple(502, "<html>", AppError.Unreachable),
      Triple(500, "{}", AppError.Unreachable),
    )) {
      answer(code, body)
      assertEquals("$code $body", expected, error())
    }
  }

  @Test
  fun `no answer is unreachable, or offline when the device has no network`() {
    server.close()
    assertEquals(AppError.Unreachable, error())
    transport = HttpTransport(galleryHttpClient(ClientIdentity("1", "m"), log), { endpoint }, isOffline = { true })
    assertEquals(AppError.Offline, error())
  }

  @Test
  fun `an answer may take a minute, and a client that waits longer still does`() {
    fun waits(client: OkHttpClient): Int {
      var waited = -1
      val seen = client.newBuilder().addInterceptor { chain -> waited = chain.readTimeoutMillis(); chain.proceed(chain.request()) }.build()
      answer(200)
      runBlocking { HttpTransport(seen, { endpoint }).execute(ApiRequest("GET", listOf("x"))) }
      return waited
    }
    val app = galleryHttpClient(ClientIdentity("1", "m"), log)
    assertEquals(60_000, waits(app))
    assertEquals(300_000, waits(app.newBuilder().readTimeout(Duration.ofMinutes(5)).build()))
    assertEquals("none at all", 0, waits(app.newBuilder().readTimeout(Duration.ZERO).build()))
  }

  @Test
  fun `nothing is sent before there is a server`() {
    endpoint = null
    assertEquals(AppError.Unauthorized, error())
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `cancelling ends the request`() = runBlocking {
    server.enqueue(MockResponse.Builder().headersDelay(LONG, TimeUnit.MILLISECONDS).build())
    val request = async(kotlinx.coroutines.Dispatchers.IO) { transport.execute(ApiRequest("GET", listOf("slow"))) }
    server.takeRequest()
    assertEquals(1, client.dispatcher.runningCallsCount())
    request.cancelAndJoin()
    eventually("the call itself has ended") { client.dispatcher.runningCallsCount() == 0 }
  }

  @Test
  fun `the log says what happened, not where or with what`() {
    answer(200)
    answer(404, """{"message":"secret text"}""")
    runBlocking { transport.execute(ApiRequest("GET", listOf("assets", "1"), listOf("key" to "share-key"), null)) }
    error(ApiRequest("POST", listOf("auth", "login"), body = """{"password":"hunter2"}"""))
    server.close()
    error()
    val text = ByteArrayOutputStream().also { log.export(it) }.toString(Charsets.UTF_8)
    assertEquals(text, 3, text.lines().count { it.isNotEmpty() })
    assertTrue(text, Regex("D http: GET /api/assets/1 200 \\d+ ms").containsMatchIn(text))
    assertTrue(text, Regex("W http: POST /api/auth/login 404 \\d+ ms").containsMatchIn(text))
    assertTrue(text, "W http: GET /api/x failed after" in text)
    for (secret in listOf("share-key", "hunter2", "secret text", server.hostName, "${server.port}")) assertFalse("$secret in $text", secret in text)
  }
}
