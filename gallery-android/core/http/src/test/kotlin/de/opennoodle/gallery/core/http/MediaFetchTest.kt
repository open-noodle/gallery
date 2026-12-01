package de.opennoodle.gallery.core.http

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

/** Pictures through the session's connection, whose own rules are ServerConnectionTest's. */
class MediaFetchTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val account = AccountKey(RemoteId(0, 1), "a")
  private val server = FakeServer().start()
  private val elsewhere = FakeServer().start()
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
  private val connection = ServerConnection(
    scope, sessions, galleryHttpClient(ClientIdentity("1", "m"), log), { emptyList() }, FakeNetwork(), MutableStateFlow(false), log,
  )
  private val session: Session = runBlocking {
    val endpoint = server.web.url("/api")
    sessions.signIn(account, SessionSecret("$endpoint", "a-token", SignedInUser("", ""), setOf(endpoint.origin), setOf(endpoint.origin)))
  }
  private val path = listOf("assets", "x", "thumbnail")
  private val picture = ByteArray(200_000) { it.toByte() }

  init {
    server.answers["/api/users/me"] = { json("""{"id":"${account.userId}"}""") }
  }

  @After
  fun stop() {
    scope.cancel()
    server.web.close()
    elsewhere.web.close()
  }

  private fun image(bytes: ByteArray = picture, type: String = "image/webp") =
    MockResponse.Builder().addHeader("Content-Type", type).body(Buffer().write(bytes))

  private fun answer(response: MockResponse) {
    server.answers["/api/assets/x/thumbnail"] = { response }
  }

  private fun fetch(most: Long = 1L shl 20, of: Session = session) = runBlocking { connection.fetchMedia(of, path, listOf("size" to "thumbnail", "c" to "a+b/="), most) }

  private fun fails(most: Long = 1L shl 20, of: Session = session): AppError = runCatching { fetch(most, of) }.exceptionOrNull().let { (it as AppException).error }

  @Test
  fun `every byte, with the session's credentials and the version in the query`() {
    answer(image().build())
    assertArrayEquals(picture, fetch())
    val request = server.requests.single { it.url.encodedPath.endsWith("thumbnail") }
    assertEquals("a+b/=", request.url.queryParameter("c"))
    assertEquals("thumbnail", request.url.queryParameter("size"))
    assertTrue("immich_access_token=a-token" in request.headers["Cookie"].orEmpty())
    assertEquals("no cache keeps what it does not know whose it is", "no-store", request.headers["Cache-Control"])
  }

  @Test
  fun `bytes without a type are taken`() {
    answer(image(type = "application/octet-stream").build())
    assertArrayEquals(picture, fetch())
  }

  @Test
  fun `the server may keep it elsewhere, which learns nothing of the session`() {
    answer(redirect("${elsewhere.web.url("/bucket/x")}", 302))
    elsewhere.answers["/bucket/x"] = { image().build() }
    assertArrayEquals(picture, fetch())
    val request = elsewhere.requests.single()
    assertNull(request.headers["Cookie"])
  }

  @Test
  fun `errors are the ones of any call`() {
    for ((code, error) in mapOf(404 to AppError.Gone, 403 to AppError.Forbidden, 400 to AppError.Validation("no"), 500 to AppError.Unreachable)) {
      answer(json("""{"message":"no"}""", code))
      assertEquals(error, fails())
    }
  }

  @Test
  fun `a page or a document is no picture`() {
    answer(json("{}"))
    assertEquals(AppError.Unreachable, fails())
    answer(page())
    assertEquals(AppError.Unreachable, fails())
  }

  @Test
  fun `what is larger than it may be is not read to its end`() {
    answer(image().build())
    assertEquals(AppError.Validation("too large"), fails(most = 1_000))
    // Without a length, too.
    answer(MockResponse.Builder().addHeader("Content-Type", "image/webp").chunkedBody(Buffer().write(picture), 4_096).build())
    assertEquals(AppError.Validation("too large"), fails(most = 1_000))
    assertArrayEquals(picture, fetch())
  }

  @Test
  fun `half a picture is none`() {
    answer(image().onResponseBody(SocketEffect.CloseSocket()).build())
    assertEquals(AppError.Unreachable, fails())
  }

  @Test
  fun `nothing is asked for another session, or after this one`() {
    answer(image().build())
    assertEquals(AppError.Unauthorized, fails(of = Session(account, 99)))
    runBlocking { sessions.signOut() }
    assertEquals(AppError.Unauthorized, fails())
    assertEquals(0, server.requests.count { it.url.encodedPath.endsWith("thumbnail") })
  }

  @Test
  fun `a screen of pictures is fetched over the connections of the one before`() = runBlocking {
    answer(image(ByteArray(12_000)).headersDelay(100, TimeUnit.MILLISECONDS).build())
    repeat(3) {
      List(32) { async(Dispatchers.Default) { connection.fetchMedia(session, path) } }.forEach { it.await() }
      // Somebody looks at them.
      delay(300)
    }
    val connections = server.requests.filter { it.url.encodedPath.endsWith("thumbnail") }.map { it.connectionIndex }.toSet()
    assertTrue("${connections.size}", connections.size <= 36)
  }

  @Test
  fun `cancelling ends the request`() = runBlocking {
    answer(image().throttleBody(1_000, 1, TimeUnit.SECONDS).build())
    val fetching = async(Dispatchers.Default) { connection.fetchMedia(session, path) }
    while (server.requests.none { it.url.encodedPath.endsWith("thumbnail") }) delay(10)
    delay(200)
    assertEquals(1, connection.client.dispatcher.runningCallsCount())
    withTimeout(5_000) {
      fetching.cancelAndJoin()
      while (connection.client.dispatcher.runningCallsCount() > 0) delay(10)
    }
  }
}
