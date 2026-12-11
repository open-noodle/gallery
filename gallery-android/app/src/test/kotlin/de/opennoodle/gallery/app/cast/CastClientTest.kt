package de.opennoodle.gallery.app.cast

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CastPhase
import de.opennoodle.gallery.core.api.CastPlayer
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.api.CastShown
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.rest.cast.CastKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Casting against a television of the test's own (`gcast.service.dart`, `gcast.repository.dart`, `cast_action_test.dart`): the
 * channel, the default receiver, a photo and a video, what the phone takes away and what the receiver gets to fetch with.
 */
class CastClientTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val tv = FakeReceiver()
  private val media = FakeMedia()
  private val times = CastTimes(connectMs = 3_000, heartbeatMs = 200, silentMs = 60_000, pollMs = 100, goodbyeMs = 2_000)
  private val living = CastReceiver("tv-1", "Living room")
  private val finder = CastFinder { listOf(FoundReceiver(living, "127.0.0.1", tv.port)) }
  private val client = CastClient(scope, finder, CastTls, media, times)

  @After
  fun close() {
    runBlocking { client.disconnect() }
    tv.close()
    scope.cancel()
  }

  private fun photo(n: Long, kind: AssetKind = AssetKind.Image, remote: Boolean = true, name: String = "IMG_$n.jpg") = AssetDetails(
    AssetRef(RowKey(0, n), if (remote) RemoteId(1, n) else null, if (remote) null else DeviceKey("external_primary", "1", n)), RemoteId(9, 9), kind, name,
    0, 0, 4000, 3000, null, false, false, null, false, false, AssetVisibility.Timeline, null, null, null, null, null, null, 0,
  )

  private fun connected() = runBlocking {
    assertEquals(listOf(living), client.discover())
    assertNull(client.connect(living))
  }

  private fun eventually(what: String, check: () -> Boolean) = runBlocking {
    withTimeout(5_000) { while (!check()) delay(10) }
    assertTrue(what, check())
  }

  // ---- the wire

  @Test
  fun `a message goes over as protobuf with its length, and comes back whole`() {
    val message = CastMessage("sender-1", "receiver-0", "urn:x-cast:com.google.cast.tp.connection", """{"type":"CONNECT"}""")
    val out = ByteArrayOutputStream().also { CastWire.write(it, message) }.toByteArray()
    assertEquals(out.size - 4, (out[0].toInt() shl 24) or (out[1].toInt() shl 16) or (out[2].toInt() shl 8) or (out[3].toInt() and 0xff))
    assertEquals(message, CastWire.read(DataInputStream(ByteArrayInputStream(out))))
    assertNull("the end of the stream is no message", CastWire.read(DataInputStream(ByteArrayInputStream(ByteArray(0)))))
  }

  @Test
  fun `a message too large, or that is none, is refused`() {
    val huge = byteArrayOf(0x7f, 0, 0, 0)
    assertThrows { CastWire.read(DataInputStream(ByteArrayInputStream(huge))) }
    assertThrows { CastWire.decode(byteArrayOf(0x12, 0x40, 0x41)) }
    assertThrows { CastWire.decode(byteArrayOf(0x0f)) }
  }

  private fun assertThrows(block: () -> Unit) {
    try {
      block()
    } catch (_: IOException) {
      return
    }
    throw AssertionError("nothing was thrown")
  }

  // ---- connecting

  @Test
  fun `connecting opens the channel, launches the default receiver and joins it, as Flutter does`() {
    connected()
    assertTrue(tv.waitFor("connection CONNECT to web-1"))
    assertEquals(CastPhase.Connected, client.state.value.phase)
    assertEquals(living, client.state.value.receiver)
    assertEquals(listOf("connection CONNECT to receiver-0", "receiver LAUNCH to receiver-0", "connection CONNECT to web-1"), tv.heard.filter { !it.startsWith("heartbeat") }.take(3))
    assertEquals("CC1AD845", tv.payloads.first { it.second["type"].toString() == "\"LAUNCH\"" }.second["appId"].toString().trim('"'))
  }

  @Test
  fun `a television that does not launch the receiver is given up, and said so`() {
    tv.launches = false
    runBlocking { client.discover() }
    val error = runBlocking { client.connect(living) }
    assertEquals(AppError.Unreachable, error)
    assertEquals(CastPhase.Idle, client.state.value.phase)
    assertEquals(AppError.Unreachable, client.state.value.error)
  }

  @Test
  fun `one that takes the connection and never answers is given up`() {
    val mute = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
    try {
      val silent = CastClient(scope, { listOf(FoundReceiver(living, "127.0.0.1", mute.localPort)) }, CastTls, media, times.copy(connectMs = 800))
      val error = runBlocking {
        silent.discover()
        withTimeout(5_000) { silent.connect(living) }
      }
      assertEquals(AppError.Unreachable, error)
      assertEquals(CastPhase.Idle, silent.state.value.phase)
    } finally {
      mute.close()
    }
  }

  @Test
  fun `one that was not found cannot be connected to`() {
    assertEquals(AppError.Gone, runBlocking { client.connect(CastReceiver("elsewhere", "Kitchen")) })
  }

  @Test
  fun `the heartbeat is answered, and the phone asks for one too`() {
    connected()
    tv.say("sender-x", "receiver-0", FakeReceiver.HEARTBEAT, kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("PING")) })
    // It answers whoever asked: here the receiver itself.
    assertTrue(tv.waitFor("heartbeat PONG to receiver-0"))
    assertTrue(tv.waitFor("heartbeat PING to receiver-0"))
  }

  // ---- showing

  @Test
  fun `a photo is sent as the address the receiver fetches it from`() {
    connected()
    assertEquals(CastShown.Shown, runBlocking { client.show(photo(1)) })
    val media = tv.loaded.poll(5, TimeUnit.SECONDS)!!
    assertEquals("\"https://photos.test/api/assets/${RemoteId(1, 1)}/thumbnail?size=fullsize&apiKey=pass\"", media["contentUrl"].toString())
    assertEquals("\"image/jpeg\"", media["contentType"].toString())
    assertEquals(RemoteId(1, 1), client.state.value.showing)
    assertEquals("the same photo is not sent again", CastShown.Same, runBlocking { client.show(photo(1)) })
    assertEquals(1, tv.heard.count { it == "media LOAD to web-1" })
  }

  @Test
  fun `a video plays there, and its place and length come back while it plays`() {
    connected()
    runBlocking { client.show(photo(2, AssetKind.Video, name = "clip.mov")) }
    val media = tv.loaded.poll(5, TimeUnit.SECONDS)!!
    assertEquals("\"video/mp4\"", media["contentType"].toString())
    eventually("it asks where the video is") { client.state.value.positionMs == 7_500L }
    assertEquals(61_000L, client.state.value.durationMs)
    assertEquals(CastPlayer.Playing, client.state.value.player)
    client.play(false)
    assertTrue(tv.waitFor("media PAUSE to web-1"))
    eventually("it says it paused") { client.state.value.player == CastPlayer.Paused }
  }

  @Test
  fun `a photo only this phone has takes what is shown away, and says why`() {
    connected()
    runBlocking { client.show(photo(1)) }
    assertEquals(CastShown.DeviceOnly, runBlocking { client.show(photo(3, remote = false)) })
    assertTrue(tv.waitFor("media STOP to web-1"))
    assertNull(client.state.value.showing)
    assertTrue("still connected", client.state.value.isConnected)
  }

  @Test
  fun `a pass that cannot be had is said, and nothing is sent`() {
    connected()
    media.failing = AppError.Forbidden
    assertEquals(CastShown.Failed(AppError.Forbidden), runBlocking { client.show(photo(1)) })
    assertFalse("media LOAD to web-1" in tv.heard)
  }

  @Test
  fun `nothing is shown without a connection`() {
    assertEquals(CastShown.NotConnected, runBlocking { client.show(photo(1)) })
  }

  // ---- ending

  @Test
  fun `disconnecting stops the receiver's app, closes the channel and takes the pass back`() {
    connected()
    runBlocking { client.show(photo(1)) }
    runBlocking { client.disconnect() }
    assertTrue(tv.waitFor("receiver STOP to receiver-0"))
    assertEquals(FakeReceiver.SESSION, tv.payloads.last { it.second["type"].toString() == "\"STOP\"" && it.first == FakeReceiver.RECEIVER }.second["sessionId"].toString().trim('"'))
    assertTrue(tv.waitFor("connection CLOSE to web-1"))
    eventually("the pass is taken back") { media.released == 1 }
    assertEquals(CastPhase.Idle, client.state.value.phase)
    assertNull(client.state.value.receiver)
  }

  @Test
  fun `a television switched off ends casting, and the pass is taken back`() {
    connected()
    tv.drop()
    eventually("it notices") { client.state.value.phase == CastPhase.Idle }
    eventually("the pass is taken back") { media.released == 1 }
  }

  @Test
  fun `the app closed on the television, or taken by another phone, ends casting here`() {
    connected()
    tv.closeApp("sender")
    eventually("it notices") { client.state.value.phase == CastPhase.Idle }
  }

  @Test
  fun `a television that falls silent is given up`() {
    val quiet = CastClient(scope, finder, CastTls, media, times.copy(silentMs = 300, heartbeatMs = 100))
    runBlocking {
      quiet.discover()
      assertNull(quiet.connect(living))
    }
    tv.close()
    eventually("silence ends it") { quiet.state.value.phase == CastPhase.Idle }
  }

  @Test
  fun `another television first ends the one connected`() {
    val kitchen = FakeReceiver()
    try {
      val two = CastReceiver("tv-2", "Kitchen")
      val both = CastClient(scope, { listOf(FoundReceiver(living, "127.0.0.1", tv.port), FoundReceiver(two, "127.0.0.1", kitchen.port)) }, CastTls, media, times)
      runBlocking {
        both.discover()
        assertNull(both.connect(living))
        assertNull(both.connect(two))
      }
      assertTrue(tv.waitFor("receiver STOP to receiver-0"))
      assertEquals(two, both.state.value.receiver)
      runBlocking { both.disconnect() }
    } finally {
      kitchen.close()
    }
  }

  /** A pass that is always the same, and says how often it was taken back. */
  private class FakeMedia : CastMedia {
    var failing: AppError? = null
    @Volatile var released = 0
    override suspend fun of(photo: AssetDetails): CastItem? {
      failing?.let { throw AppException(it) }
      val id = photo.ref.remote ?: return null
      val video = photo.kind == AssetKind.Video
      val path = if (video) "video/playback?" else "thumbnail?size=fullsize&"
      return CastItem("https://photos.test/api/assets/$id/${path}apiKey=pass", ServerCastMedia.contentTypeOf(photo), video)
    }

    override suspend fun release() {
      released++
    }
  }
}

/**
 * The whole way: the receiver fetches from a server of the test's own with the pass it was given, and never sees the session's
 * token; the pass is made once, taken back at the end, and one left by an ended process is taken back at the next start.
 */
class CastPassTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val tv = FakeReceiver(fetch = true)
  private val web = MockWebServer()
  private val calls = CopyOnWriteArrayList<String>()
  private val session = Session(AccountKey(RemoteId(5, 5), "here"), 1)
  private val keyId = RemoteId(7, 7)
  private val made = java.util.concurrent.atomic.AtomicLong(7)

  /** The server answers so many deletions with an error before it takes them. */
  private val refusing = java.util.concurrent.atomic.AtomicInteger(0)

  private fun start() {
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val line = "${request.method} ${request.url.encodedPath}${request.url.encodedQuery?.let { "?$it" }.orEmpty()} ${request.headers["Authorization"].orEmpty()}".trim()
        calls += line
        val path = request.url.encodedPath
        return when {
          request.method == "POST" && path == "/api/api-keys" ->
            MockResponse.Builder().code(201).addHeader("Content-Type", "application/json")
              .body("""{"secret":"scoped-secret","apiKey":{"id":"${RemoteId(7, made.getAndIncrement())}","name":"Gallery Cast","permissions":["asset.view","asset.download"]}}""").build()
          request.method == "DELETE" && refusing.getAndDecrement() > 0 -> MockResponse.Builder().code(503).body("{}").build()
          request.method == "DELETE" -> MockResponse.Builder().code(204).build()
          // As the server does: only the pass opens the photo.
          path.endsWith("/thumbnail") && request.url.queryParameter("apiKey") == "scoped-secret" -> MockResponse.Builder().body("jpeg").build()
          else -> MockResponse.Builder().code(401).body("{}").build()
        }
      }
    }
    web.start()
  }

  @After
  fun close() {
    tv.close()
    web.close()
    scope.cancel()
  }

  private fun casting(kept: KeptPasses): Pair<CastClient, ServerCastMedia> {
    val transport = HttpTransport(okhttp3.OkHttpClient(), { web.url("/api") })
    val media = ServerCastMedia({ session }, { "${web.url("/api")}" }, { CastKeys(transport) }, kept, scope, retryMs = 50)
    val living = CastReceiver("tv-1", "Living room")
    return CastClient(scope, { listOf(FoundReceiver(living, "127.0.0.1", tv.port)) }, CastTls, media, CastTimes(heartbeatMs = 10_000)) to media
  }

  private fun photo(n: Long) = AssetDetails(
    AssetRef(RowKey(0, n), RemoteId(1, n), null), RemoteId(9, 9), AssetKind.Image, "IMG_$n.heic", 0, 0, 4000, 3000, null, false, false, null, false, false,
    AssetVisibility.Timeline, null, null, null, null, null, null, 0,
  )

  @Test
  fun `the receiver fetches with a pass that may only look, made once and taken back at the end`() {
    start()
    val kept = PassFiles(folder.root)
    val (client, _) = casting(kept)
    runBlocking {
      client.discover()
      assertNull(client.connect(client.discover().single()))
      assertEquals(CastShown.Shown, client.show(photo(1)))
      tv.loaded.poll(5, TimeUnit.SECONDS)
      assertEquals(CastShown.Shown, client.show(photo(2)))
      tv.loaded.poll(5, TimeUnit.SECONDS)
    }
    assertEquals(listOf(200 to "jpeg", 200 to "jpeg"), tv.fetched)
    assertEquals("a HEIC arrives as the server's JPEG", "\"image/jpeg\"", tv.payloads.last { it.second["type"].toString() == "\"LOAD\"" }.second["media"]!!.let { (it as kotlinx.serialization.json.JsonObject)["contentType"].toString() })
    assertEquals(1, calls.count { it.startsWith("POST /api/api-keys") })
    val made = calls.single { it.startsWith("POST /api/api-keys") }
    assertTrue(made, made.isNotEmpty())
    assertEquals(setOf(keyId), kept.read(session.account))
    assertTrue("nothing the receiver heard holds the session's token", tv.payloads.none { "Bearer" in it.second.toString() || "sessionKey" in it.second.toString() })
    runBlocking { client.disconnect() }
    // Once disconnecting returns, the pass is gone, not on its way.
    assertTrue(calls.any { it.startsWith("DELETE /api/api-keys/$keyId") })
    assertEquals(emptySet<RemoteId>(), kept.read(session.account))
  }

  @Test
  fun `a pass the server would not take back is asked for again until it is`() {
    start()
    val kept = PassFiles(folder.root)
    val (client, _) = casting(kept)
    runBlocking {
      client.connect(client.discover().single())
      client.show(photo(1))
      refusing.set(2)
      client.disconnect()
      withTimeout(5_000) { while (kept.read(session.account).isNotEmpty()) delay(10) }
    }
    assertEquals(3, calls.count { it.startsWith("DELETE /api/api-keys/$keyId") })
  }

  @Test
  fun `a pass that could not be taken back is not forgotten when another is made, and the next start takes both back`() {
    start()
    val kept = PassFiles(folder.root)
    val left = RemoteId(8, 8)
    kept.add(session.account, left)
    refusing.set(1)
    val (client, _) = casting(kept)
    runBlocking {
      client.connect(client.discover().single())
      assertEquals(CastShown.Shown, client.show(photo(1)))
    }
    assertEquals("the one left behind is still known beside the new one", setOf(left, keyId), kept.read(session.account))
    // The process ends here, while casting. The next one takes back what is known.
    val transport = HttpTransport(okhttp3.OkHttpClient(), { web.url("/api") })
    val next = ServerCastMedia({ session }, { "${web.url("/api")}" }, { CastKeys(transport) }, PassFiles(folder.root), scope, retryMs = 50)
    runBlocking { next.tidy(session) }
    assertEquals(emptySet<RemoteId>(), kept.read(session.account))
    assertTrue(calls.any { it.startsWith("DELETE /api/api-keys/$keyId") })
    assertEquals(2, calls.count { it.startsWith("DELETE /api/api-keys/$left") })
  }

  @Test
  fun `a pass left by an ended process is taken back before a new one is made`() {
    start()
    val kept = PassFiles(folder.root)
    val left = RemoteId(8, 8)
    kept.add(session.account, left)
    val (client, _) = casting(kept)
    runBlocking {
      client.discover()
      client.connect(client.discover().single())
      client.show(photo(1))
    }
    val order = calls.filter { "api-keys" in it }.map { it.substringBefore(" Bearer").trim() }
    assertEquals(listOf("DELETE /api/api-keys/$left", "POST /api/api-keys"), order)
    runBlocking { client.disconnect() }
  }

  @Test
  fun `the request for a pass asks to view and download, nothing more`() {
    start()
    val (client, _) = casting(PassFiles(folder.root))
    runBlocking {
      client.discover()
      client.connect(client.discover().single())
      client.show(photo(1))
      client.disconnect()
    }
    val body = web.takeRequest().body?.utf8().orEmpty()
    assertTrue(body, body.contains("\"permissions\":[\"asset.view\",\"asset.download\"]"))
  }
}
