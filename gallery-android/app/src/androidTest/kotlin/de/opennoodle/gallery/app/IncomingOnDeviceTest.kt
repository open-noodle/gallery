package de.opennoodle.gallery.app

import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import de.opennoodle.gallery.app.platform.IncomingReader
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import de.opennoodle.gallery.feature.incoming.BatchStore
import de.opennoodle.gallery.feature.incoming.Problem
import de.opennoodle.gallery.feature.incoming.Purpose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * What other apps hand over, on a real Android: their provider is the test package's ([SenderProvider]), a package of its own.
 * Without a server the rules of reading; with `-e server` the whole way, from a share or a link to the server (tools/device-incoming.sh).
 */
class IncomingOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val arguments = InstrumentationRegistry.getArguments()
  private val device = UiDevice.getInstance(instrumentation)
  private val core = runBlocking { (context.applicationContext as GalleryApp).graph.core.await() }
  private val folder = File(context.cacheDir, "incoming-test-${System.nanoTime()}")
  private val store = BatchStore(folder)
  private val reader = IncomingReader(context, store)

  private fun sent(name: String): Uri = SenderProvider.uri(name)

  private fun bytes(uri: Uri) = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

  @Test
  fun sharedFilesAreCopiedByTheRulesAndNothingOfThisAppIsRead() = runBlocking<Unit> {
    val secret = File(context.cacheDir, "shared/secret.png").apply { parentFile!!.mkdirs(); writeBytes(SenderProvider.PNG) }
    val own = FileProvider.getUriForFile(context, "${context.packageName}.files", secret)
    val locked = Uri.parse("content://${context.packageName}.locked/outgoing-locked/x.png")
    val private = Uri.fromFile(File(context.noBackupFilesDir, "core/core.sqlite"))
    val shared = arrayListOf(sent("photo.png"), sent("clip.mp4"), sent("doc"), sent("evil"), sent("huge"), sent("denied"), own, locked, private, sent("unknown"), sent("renamed"))
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, shared)
    val received = reader.received(intent)!!
    val batch = reader.copy(store.create(Purpose.Upload), received)
    assertTrue(batch.ready)
    val files = batch.files
    assertEquals(
      listOf(null, null, Problem.NotMedia, null, Problem.TooLarge, Problem.Unreadable, Problem.Unreadable, Problem.Unreadable, Problem.Unreadable, null, null),
      files.map { it.problem },
    )
    assertEquals(listOf("photo.png", "clip.mp4"), files.take(2).map { it.name })
    assertEquals("no folder, no hidden turn of the writing, and an ending of its type", "gpj.xml.png", files[3].name)
    assertEquals("the sender's word where the provider does not know", "image/*", files[9].type)
    assertEquals("Holiday.png", files[10].name)
    assertTrue(bytes(sent("photo.png")).contentEquals(store.fileOf(batch.id, 0)!!.readBytes()))
    assertTrue(bytes(sent("clip.mp4")).contentEquals(store.fileOf(batch.id, 1)!!.readBytes()))
    for (index in 4..8) assertTrue("$index", store.fileOf(batch.id, index)?.exists() != true)
    assertTrue("nothing of the app was touched", secret.readBytes().contentEquals(SenderProvider.PNG))
    folder.deleteRecursively()
  }

  @Test
  fun atMost500AreTakenOneIsShownAndBrokenParcelsAreNothing() {
    val many = ArrayList((0..500).map { sent("photo.png?n=$it") })
    val received = reader.received(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, many))!!
    assertEquals(500 to 1, received.addresses.size to received.leftOut)
    val viewed = reader.received(Intent(Intent.ACTION_VIEW).setDataAndType(sent("photo.png"), "image/png"))!!
    assertEquals(Purpose.View to 1, viewed.purpose to viewed.addresses.size)
    assertNull("a link is no file", reader.received(Intent(Intent.ACTION_VIEW, Uri.parse("immich://asset?id=x"))))
    assertNull(reader.received(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, "content://x/y")))
    assertNull(reader.received(Intent(Intent.ACTION_SEND).setType("image/png")))
    val clipped = Intent(Intent.ACTION_SEND).setType("image/png").apply { clipData = ClipData.newRawUri(null, sent("photo.png")) }
    assertEquals(listOf(sent("photo.png")), reader.received(clipped)!!.addresses)
  }

  // The whole way, on a server of tools/testserver.sh

  private val http = OkHttpClient()
  private val address get() = checkNotNull(arguments.getString("server"))
  private var token: String? = null

  private fun call(method: String, path: String, body: String? = null): String {
    val content = body?.toRequestBody("application/json".toMediaType())
    val request = Request.Builder().url("$address/api$path").method(method, content).apply { token?.let { header("Authorization", "Bearer $it") } }
    return http.newCall(request.build()).execute().use { response -> response.body.string().also { check(response.isSuccessful) { "$method $path ${response.code} $it" } } }
  }

  private fun login(email: String) {
    token = null
    token = Json.parseToJsonElement(call("POST", "/auth/login", """{"email":"$email","password":"password"}""")).jsonObject.getValue("accessToken").jsonPrimitive.content
  }

  private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun find(bytes: ByteArray): String? {
    val answer = call("POST", "/assets/bulk-upload-check", """{"assets":[{"id":"x","checksum":"${sha1(bytes)}"}]}""")
    return Json.parseToJsonElement(answer).jsonObject.getValue("results").jsonArray.single().jsonObject["assetId"]?.jsonPrimitive?.content
  }

  private suspend fun signIn() {
    login("alice@test.local")
    val email = "incoming-${UUID.randomUUID()}@test.local"
    call("POST", "/admin/users", """{"email":"$email","password":"password","name":"Incoming","shouldChangePassword":false}""")
    login(email)
    core.signIn.signOut()
    val server = (core.signIn.find(address) as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, core.signIn.withPassword(server, email, "password"))
    core.appSettings.change { it.copy(introduced = true, readOnly = false) }
  }

  private fun start(intent: Intent) {
    context.startActivity(intent.setComponent(ComponentName(context, MainActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
  }

  private fun tap(tag: String) = checkNotNull(device.wait(Until.findObject(By.res(tag)), WAIT) ?: null.also { screen("no $tag") }) { "no $tag on screen" }.click()

  /** What is on screen goes to the log when it is not what was waited for. */
  private fun shows(tag: String) = device.wait(Until.hasObject(By.res(tag)), WAIT).also { if (!it) screen("no $tag") }

  private fun screen(why: String) {
    val out = java.io.ByteArrayOutputStream()
    device.dumpWindowHierarchy(out)
    Log.i(TAG, "$why: " + Regex("resource-id=\"([^\"]+)\"|text=\"([^\"]+)\"").findAll(out.toString()).joinToString(" ") { it.value })
  }

  private suspend fun until(what: String, check: suspend () -> Boolean) = withTimeout(60_000) {
    while (!check()) delay(250)
    Log.i(TAG, "$what")
  }

  @Test
  fun aShareIsUploadedIntoTheChosenAlbumAndAnOpenedFileWithItsButton() = runBlocking<Unit> {
    assumeTrue("needs -e server", arguments.getString("server") != null)
    signIn()
    val before = store(core).batches().map { it.id }.toSet()
    fun ours() = store(core).batches().filter { it.id !in before }
    val album = Json.parseToJsonElement(call("POST", "/albums", """{"albumName":"Shared in"}""")).jsonObject.getValue("id").jsonPrimitive.content
    until("the album is synced") { core.sync.sync(); core.collections.albums.first().any { "${it.id}" == album } }
    start(Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(sent("photo.png"), sent("doc"), sent("clip.mp4"))))
    assertTrue(shows("incoming"))
    tap("choose-target")
    tap("choice:target-$album")
    tap("upload")
    assertTrue(shows("done"))
    val photo = bytes(sent("photo.png"))
    val clip = bytes(sent("clip.mp4"))
    val ids = listOf(photo, clip).map { checkNotNull(find(it)) }
    assertNull("the document stayed where it was", find(bytes(sent("doc"))))
    until("both are in the album") {
      val found = call("POST", "/search/metadata", """{"albumIds":["$album"]}""")
      Json.parseToJsonElement(found).jsonObject.getValue("assets").jsonObject.getValue("items").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet() == ids.toSet()
    }
    tap("done")
    until("the copies are gone") { ours().isEmpty() }

    start(Intent(Intent.ACTION_VIEW).setDataAndType(sent("renamed"), "image/png"))
    assertTrue(shows("picture"))
    assertNull("shown, not imported", find(bytes(sent("renamed"))))
    tap("upload")
    assertTrue(shows("uploaded"))
    assertNotNull(find(bytes(sent("renamed"))))
    device.pressBack()
    until("the copy is gone") { ours().isEmpty() }
  }

  @Test
  fun linksOpenTheirPlaceOnTheServerSignedInToAndWhatDoesNotOpenSaysSo() = runBlocking<Unit> {
    assumeTrue("needs -e server", arguments.getString("server") != null)
    signIn()
    val photo = bytes(sent("photo.png"))
    start(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, sent("photo.png")))
    tap("upload")
    assertTrue(shows("done"))
    tap("done")
    val id = find(photo)!!
    until("the photo is synced") { core.sync.sync(); core.timelines.rowOf(de.opennoodle.gallery.core.model.RemoteId.parse(id)!!) != null }
    start(Intent(Intent.ACTION_VIEW, Uri.parse("https://my.noodle.gallery/photos/$id")))
    assertTrue("the viewer", shows("viewer-page"))
    device.pressBack()
    start(Intent(Intent.ACTION_VIEW, Uri.parse("immich://asset?id=${UUID.randomUUID()}")))
    assertTrue("not here, and said", shows("link-notice"))
    call("PATCH", "/assets", """{"ids":["$id"],"visibility":"locked"}""")
    until("the photo is locked here") { core.sync.sync(); core.timelines.rowOf(de.opennoodle.gallery.core.model.RemoteId.parse(id)!!) == null }
    start(Intent(Intent.ACTION_VIEW, Uri.parse("noodle-gallery://asset?id=$id")))
    assertTrue("a locked photo does not open from a link", shows("link-notice"))
    assertTrue(!device.hasObject(By.res("viewer-page")))
    start(Intent(Intent.ACTION_VIEW, Uri.parse("https://evil.example/photos/$id")))
    assertTrue(shows("link-notice"))
    core.signIn.signOut()
    until("signed out") { core.sessions.state.value !is SessionState.Active }
    start(Intent(Intent.ACTION_VIEW, Uri.parse("immich://album?id=${UUID.randomUUID()}")))
    assertTrue("it waits for a sign-in", device.wait(Until.hasObject(By.res(java.util.regex.Pattern.compile("pending:.*Album.*"))), WAIT))
  }

  /** For tools/device-incoming.sh, which then shares, ends the process as Android would, and opens the app again. */
  @Test
  fun signedInForTheShell() = runBlocking<Unit> {
    assumeTrue("needs -e phase sign-in", arguments.getString("phase") == "sign-in" && arguments.getString("server") != null)
    signIn()
    File(context.noBackupFilesDir, "incoming-test-user").writeText(checkNotNull(token))
  }

  private fun store(core: AppCore) = core.incoming.store

  private companion object {
    const val TAG = "GalleryIncoming"
    const val WAIT = 20_000L
  }
}
