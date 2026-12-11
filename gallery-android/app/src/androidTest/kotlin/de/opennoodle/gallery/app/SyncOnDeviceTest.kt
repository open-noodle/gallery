package de.opennoodle.gallery.app

import android.content.Intent
import android.util.Log
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DatabaseServerCache
import de.opennoodle.gallery.core.db.MainTimeline
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import de.opennoodle.gallery.core.sync.SyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.UUID
import kotlin.random.Random

/** The app's own sync, on a device: against a test server (`-e server http://…`, tools/testserver.sh), and at scale. */
class SyncOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val http = OkHttpClient()

  private class Api(val http: OkHttpClient, val address: String, val token: String? = null) {
    fun call(method: String, path: String, body: String? = null): JsonElement? {
      val content = body?.toRequestBody("application/json".toMediaType()) ?: if (method == "POST") "".toRequestBody() else null
      return send(Request.Builder().url("$address/api$path").method(method, content))
    }

    private fun send(request: Request.Builder): JsonElement? =
      http.newCall(request.apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute().use {
        val text = it.body.string()
        check(it.isSuccessful) { text }
        if (text.isEmpty()) null else Json.parseToJsonElement(text)
      }

    fun login(email: String): Api =
      Api(http, address, call("POST", "/auth/login", """{"email":"$email","password":"password"}""")!!.text("accessToken"))

    /** The smallest PNG there is, with a comment of its own. */
    fun upload(name: String) {
      val pixel = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
      val at = "2024-03-01T10:00:00.000Z"
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", name).addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "$name.png", (pixel + Random.nextBytes(16)).toRequestBody("image/png".toMediaType())).build()
      send(Request.Builder().url("$address/api/assets").post(form))
    }
  }

  @Test
  fun the_app_syncs_by_itself_and_follows_events() = runBlocking {
    val address = InstrumentationRegistry.getArguments().getString("server")
    assumeNotNull(address)
    val admin = Api(http, address!!).login("alice@test.local")
    val email = "device-${UUID.randomUUID()}@test.local"
    admin.call("POST", "/admin/users", """{"email":"$email","password":"password","name":"Device","shouldChangePassword":false}""")
    val me = Api(http, address).login(email)
    repeat(3) { me.upload("photo $it") }
    val core = (context.applicationContext as GalleryApp).graph.core.await()
    core.signIn.signOut()
    val server = (core.signIn.find(address) as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, core.signIn.withPassword(server, email, "password"))
    try {
      assertTrue(core.sync.sync())
      assertEquals(3, photos())
      val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      delay(4_000)
      me.upload("while the app is open")
      withTimeout(60_000) { while (photos() < 4) delay(200) }
      // Away, and back.
      instrumentation.runOnMainSync { activity.finish() }
      delay(2_000)
      me.upload("while it is not")
      instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      withTimeout(60_000) { while (photos() < 5) delay(200) }
      withTimeout(5_000) { core.sync.status.first { it.completedAt != null } }
    } finally {
      core.signIn.signOut()
    }
    assertEquals(0, photos())
    assertTrue(core.sessions.state.value is SessionState.SignedOut)
  }

  /** Another connection, which only reads. */
  private fun photos(): Int = BundledSQLiteDriver().open(context.noBackupFilesDir.resolve("core/core.sqlite").path).use { connection ->
    connection.prepare("PRAGMA query_only = ON").use { it.step() }
    connection.prepare("SELECT count(*) FROM remote_asset").use {
      it.step()
      it.getLong(0).toInt()
    }
  }

  // Scale

  private val viewer = UUID(7, 7).toString()

  private fun asset(i: Int): String {
    val time = Instant.ofEpochMilli(1_704_067_200_000 - i * 60_000L).toString().dropLast(1) + ".000Z"
    val checksum = Base64.getEncoder().encodeToString("checksum $i of twenty".toByteArray().copyOf(20))
    return """{"type":"AssetV2","data":{"id":"${UUID(1, i.toLong())}","ownerId":"$viewer","originalFileName":"IMG_$i.jpg","thumbhash":"1QcSHQRnh493V4dIh4eXh1h4kJUI","checksum":"$checksum","fileCreatedAt":"$time","fileModifiedAt":"$time","localDateTime":"$time","type":"IMAGE","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":4032,"height":3024,"isEdited":false,"createdAt":"$time"},"ack":"AssetV2|$i"}""" + "\n"
  }

  private fun exif(i: Int) =
    """{"type":"AssetExifV1","data":{"assetId":"${UUID(1, i.toLong())}","description":"","exifImageWidth":4032,"exifImageHeight":3024,"fileSizeInByte":${3_000_000 + i},"orientation":"1","dateTimeOriginal":"2024-01-01T00:00:00.000Z","timeZone":"UTC","latitude":52.5,"longitude":13.4,"city":"Berlin","state":"Berlin","country":"Germany","make":"Apple","model":"iPhone 15","lensModel":"main","fNumber":1.8,"focalLength":6.8,"iso":100,"exposureTime":"1/120","rating":null},"ack":"AssetExifV1|$i"}""" + "\n"

  private class Streaming(private val viewer: String, private val lines: () -> Sequence<String>) : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
      "/api/sync/stream" -> MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(object : MockResponseBody {
        override val contentLength = -1L
        override fun writeTo(sink: BufferedSink) {
          lines().forEach { sink.writeUtf8(it) }
          sink.flush()
        }
      }).onResponseEnd(SocketEffect.CloseSocket()).build()
      "/api/sync/ack" -> MockResponse(code = 204)
      else -> MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"res":"pong","id":"$viewer","major":5,"minor":12,"patch":0}""").build()
    }
  }

  @Test
  fun a_hundred_thousand_photos() = runBlocking {
    val count = 100_000
    val dir = File(context.cacheDir, "scale").apply { deleteRecursively(); mkdirs() }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val log = FileLog({ File(dir, "log") }, Redactor())
    val store = object : SessionStore {
      override suspend fun load() = StoredSession()
      override suspend fun save(stored: StoredSession) = Unit
      override suspend fun destroySecret(reason: SessionEnd) = Unit
    }
    val network = object : NetworkState {
      override val changes = MutableSharedFlow<Unit>()
      override fun isConnected() = true
      override fun fingerprint() = "home"
    }
    val db = CoreDatabase.open(BundledSQLiteDriver(), File(dir, "core.sqlite").path)
    val sessions = SessionManager.restore(scope, store, emptyList()) { throw it }
    val front = MutableStateFlow(false)
    val connection = ServerConnection(scope, sessions, galleryHttpClient(ClientIdentity("5.12.0", "test"), log), { emptyList() }, network, front, log)
    val sync = SyncCoordinator(scope, sessions, connection, db, DatabaseServerCache(db), front, MutableStateFlow(ZoneId.of("UTC")), { _, text, e -> Log.i(TAG, text, e) })
    MockWebServer().use { web ->
      web.dispatcher = Streaming(viewer) {
        (0 until count).asSequence().map(::asset) + (0 until count).asSequence().map(::exif) +
          sequenceOf("""{"type":"SyncCompleteV1","data":{},"ack":"SyncCompleteV1|1"}""" + "\n")
      }
      web.start()
      val account = AccountKey(RemoteId.parse(viewer)!!, "here")
      sessions.signIn(account, SessionSecret("${web.url("/api")}", "token", SignedInUser("", "")))
      var peak = 0L
      val runtime = Runtime.getRuntime()
      val watch = scope.launch {
        while (true) {
          peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory())
          delay(50)
        }
      }
      val from = System.nanoTime()
      assertTrue("${sync.status.value}", sync.sync())
      val ms = (System.nanoTime() - from) / 1_000_000
      watch.cancel()
      assertEquals(count, db.read { MainTimeline(account).snapshot(this, 1) }.size)
      Log.i(TAG, "${2 * count} lines in $ms ms, peak heap ${peak / 1_000_000} MB of ${runtime.maxMemory() / 1_000_000}")
      assertTrue("peak ${peak / 1_000_000} MB", peak < 200_000_000)
    }
    scope.cancel()
    db.close()
    dir.deleteRecursively()
    Unit
  }

  private companion object {
    fun JsonElement.text(name: String) = jsonObject.getValue(name).jsonPrimitive.content
    const val TAG = "GallerySync"
  }
}
