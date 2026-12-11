package de.opennoodle.gallery.app

import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.db.MainTimeline
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlin.random.Random

/**
 * The app's own graph with a real server and a real media store, in two processes: tools/device-sync.sh takes the server away
 * between them. What it looks at is the main timeline, by row: what is on the server, on the phone, or both.
 */
class SyncAndDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val arguments = InstrumentationRegistry.getArguments()
  private val http = OkHttpClient()
  private val core = runBlocking { (context.applicationContext as GalleryApp).graph.core.await() }

  private fun phase(name: String, block: suspend () -> Unit) {
    assumeTrue("not phase $name", arguments.getString("phase") == name)
    Log.i(TAG, "phase $name begins")
    runBlocking { block() }
  }

  // The server, as another client would use it

  private val address get() = checkNotNull(arguments.getString("server"))
  private var token: String? = null

  private fun send(request: Request.Builder): String =
    http.newCall(request.apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute().use { response ->
      response.body.string().also { check(response.isSuccessful) { it } }
    }

  private fun login(email: String) {
    token = null
    val body = """{"email":"$email","password":"password"}""".toRequestBody("application/json".toMediaType())
    token = Json.parseToJsonElement(send(Request.Builder().url("$address/api/auth/login").post(body))).jsonObject.getValue("accessToken").jsonPrimitive.content
  }

  private fun newUser(): String {
    login("alice@test.local")
    val email = "both-${UUID.randomUUID()}@test.local"
    val body = """{"email":"$email","password":"password","name":"Both","shouldChangePassword":false}""".toRequestBody("application/json".toMediaType())
    send(Request.Builder().url("$address/api/admin/users").post(body))
    login(email)
    return email
  }

  private fun upload(name: String, bytes: ByteArray) {
    val at = Instant.now().toString()
    val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", name).addFormDataPart("deviceId", "e2e")
      .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
      .addFormDataPart("assetData", name, bytes.toRequestBody("image/png".toMediaType())).build()
    send(Request.Builder().url("$address/api/assets").post(form))
  }

  // The phone

  /** The smallest PNG there is, and bytes of its own behind it. */
  private fun png() = Base64.getDecoder()
    .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==") + Random.nextBytes(16)

  private fun take(name: String, bytes: ByteArray = png()): ByteArray {
    val values = ContentValues().apply {
      put(MediaColumns.DISPLAY_NAME, name)
      put(MediaColumns.RELATIVE_PATH, "DCIM/Camera/")
      put(MediaColumns.MIME_TYPE, "image/png")
      put(MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), values))
    context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
    context.contentResolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
    return bytes
  }

  private fun open() = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

  // The timeline

  /** Where each row is: "server", "device" or "both", by its key. */
  private suspend fun timeline(): Map<Long, String> {
    val account = (core.sessions.state.value as? SessionState.Active)?.session?.account
    val snapshot = core.database.read { MainTimeline(account).snapshot(this, 1) }
    val rows = (0 until snapshot.size).associate { i ->
      val on = snapshot.flags[i] and (TileFlags.ON_SERVER or TileFlags.ON_DEVICE)
      snapshot.keyLow(i) to when (on) {
        TileFlags.ON_SERVER -> "server"
        TileFlags.ON_DEVICE -> "device"
        else -> "both"
      }
    }
    assertEquals("no row is there twice", snapshot.size, rows.size)
    return rows
  }

  private suspend fun shows() = timeline().values.sorted()

  /** Never more rows on the way than in the end: a photo that shows twice for a moment is a flicker. */
  private suspend fun until(what: List<String>, limit: Long): Long {
    val from = System.nanoTime()
    try {
      withTimeout(limit) {
        while (true) {
          val now = shows()
          if (now == what) break
          assertTrue("$now on the way to $what", now.size <= what.size)
          delay(20)
        }
      }
    } catch (_: TimeoutCancellationException) {
      throw AssertionError("${shows()} instead of $what after $limit ms; ${core.device.index.value} ${core.sync.status.value}")
    }
    return (System.nanoTime() - from) / 1_000_000
  }

  private suspend fun hashed(files: Int) = withTimeout(30_000) {
    while (core.database.read { long("SELECT count(*) FROM device_asset WHERE state = 'hashed'") } < files) delay(20)
  }

  @Test
  fun phase1_online() = phase("online") {
    val email = newUser()
    val both = take("both.png")
    upload("both.png", both)
    upload("server.png", png())
    core.signIn.signOut()
    val server = (core.signIn.find(address) as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, core.signIn.withPassword(server, email, "password"))
    open()
    // On the server and on the phone: one row.
    until(listOf("both", "server"), 60_000)

    val before = timeline()
    val taken = take("new.png")
    val shown = until(listOf("both", "device", "server"), 2_000)
    Log.i(TAG, "a new photo shows after $shown ms")
    val row = (timeline().keys - before.keys).single()
    hashed(2)
    assertEquals("device", timeline()[row])
    upload("new.png", taken)
    Log.i(TAG, "and is merged ${until(listOf("both", "both", "server"), 60_000)} ms after its upload")
    // The row it was: its place, a selection and an open viewer stay.
    assertEquals(before.keys + row, timeline().keys)

    take("not uploaded.png")
    until(listOf("both", "both", "device", "server"), 2_000)
    hashed(3)
  }

  /** A cold start without the server. */
  @Test
  fun phase2_offline() = phase("offline") {
    assertTrue("nobody was signed out", core.sessions.state.value is SessionState.Active)
    val before = timeline()
    assertEquals(listOf("both", "both", "device", "server"), before.values.sorted())
    open()
    take("offline.png")
    Log.i(TAG, "offline, a new photo shows after ${until(listOf("both", "both", "device", "device", "server"), 2_000)} ms")
    hashed(4)
    delay(6_000)
    assertEquals("${core.sync.status.value}", before + timeline().filterKeys { it !in before }, timeline())
    assertTrue(core.sessions.state.value is SessionState.Active)
    assertFalse(core.sync.status.value.isRunning && core.sync.status.value.received > 0)
  }

  /** Another start, with the server back: nothing has moved, and what is uploaded now merges. */
  @Test
  fun phase3_back() = phase("back") {
    val before = timeline()
    open()
    withTimeout(60_000) { while (!core.sync.sync()) delay(500) }
    assertEquals(before, timeline())
    core.signIn.signOut()
    // Only what is on the phone is left, and the hashes with it.
    assertEquals(List(4) { "device" }, shows())
    assertEquals(4L, core.database.read { long("SELECT count(*) FROM device_asset WHERE state = 'hashed'") })
  }

  private companion object {
    const val TAG = "GalleryBoth"
  }
}
