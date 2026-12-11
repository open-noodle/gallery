package de.opennoodle.gallery.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.backup.BackupSettings
import de.opennoodle.gallery.core.backup.BackupTotals
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.NetworkRules
import de.opennoodle.gallery.core.backup.Stop
import de.opennoodle.gallery.core.backup.VerifyGroup
import de.opennoodle.gallery.core.backup.VerifyOutcome
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.random.Random

/** Backup of a real media store to a real server, by the app's own graph, over several processes: tools/device-backup.sh. */
class BackupOnDeviceTest {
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

  // The server, as another client of the same user would use it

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

  /** Kept for the phases after it, which are other processes. */
  private val kept = File(context.noBackupFilesDir, "backup-test-user")

  private suspend fun newUser() {
    login("alice@test.local")
    val email = "device-${UUID.randomUUID()}@test.local"
    call("POST", "/admin/users", """{"email":"$email","password":"password","name":"Device","shouldChangePassword":false}""")
    kept.writeText(email)
    login(email)
    core.signIn.signOut()
    val server = (core.signIn.find(address) as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, core.signIn.withPassword(server, email, "password"))
  }

  private fun sameUser() = login(kept.readText())

  private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

  /** The asset with these bytes, or null. */
  private fun find(bytes: ByteArray): String? {
    val answer = call("POST", "/assets/bulk-upload-check", """{"assets":[{"id":"x","checksum":"${sha1(bytes)}"}]}""")
    return Json.parseToJsonElement(answer).jsonObject.getValue("results").jsonArray.single().jsonObject["assetId"]?.jsonPrimitive?.content
  }

  private fun asset(id: String): JsonObject = Json.parseToJsonElement(call("GET", "/assets/$id")).jsonObject

  private fun count() = Json.parseToJsonElement(call("GET", "/assets/statistics")).jsonObject.getValue("total").jsonPrimitive.content.toInt()

  private fun upload(bytes: ByteArray) {
    val at = "2024-03-01T10:00:00.000Z"
    val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", "x").addFormDataPart("deviceId", "e2e")
      .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at).addFormDataPart("assetData", "x.png", bytes.toRequestBody()).build()
    http.newCall(Request.Builder().url("$address/api/assets").header("Authorization", "Bearer $token").post(form).build()).execute().use { check(it.isSuccessful) }
  }

  // The phone

  /** The smallest PNG there is, and bytes of its own behind it. */
  private fun png(size: Int = 16) = Base64.getDecoder()
    .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfz0AEYBxVSF+FABJADveWkH6oAAAAAElFTkSuQmCC") + Random.nextBytes(size)

  private fun take(name: String, bytes: ByteArray, favorite: Boolean = false): Uri {
    val values = ContentValues().apply {
      put(MediaColumns.DISPLAY_NAME, name)
      put(MediaColumns.RELATIVE_PATH, "DCIM/Camera/")
      put(MediaColumns.MIME_TYPE, "image/png")
      put(MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), values))
    write(uri, bytes)
    context.contentResolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0); if (favorite) put(MediaColumns.IS_FAVORITE, 1) }, null, null)
    return uri
  }

  private fun write(uri: Uri, bytes: ByteArray) = context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }

  private fun uriOf(name: String): Uri {
    val images = MediaStore.Images.Media.getContentUri("external_primary")
    context.contentResolver.query(images, arrayOf(MediaColumns._ID), "${MediaColumns.DISPLAY_NAME} = ?", arrayOf(name), null)!!.use {
      check(it.moveToFirst()) { "no $name" }
      return ContentUris.withAppendedId(images, it.getLong(0))
    }
  }

  private fun read(name: String) = context.contentResolver.openInputStream(uriOf(name))!!.use { it.readBytes() }

  private fun open() = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

  private suspend fun until(what: String, limit: Long = 60_000, condition: suspend () -> Boolean): Long {
    val began = System.nanoTime()
    try {
      withTimeout(limit) { while (!condition()) delay(50) }
    } catch (_: TimeoutCancellationException) {
      throw AssertionError("not in $limit ms: $what; ${core.backup.status()} ${core.backup.stopped.value} ${core.device.index.value}")
    }
    return (System.nanoTime() - began) / 1_000_000
  }

  private suspend fun totals(): BackupTotals? = core.backup.status().totals

  private suspend fun backedUp(photos: Int) = until("$photos backed up", 120_000) { totals()?.let { it.total == photos && it.backedUp == photos } == true }

  private suspend fun assertVerified(photos: Int) =
    assertEquals(mapOf(VerifyGroup.BackedUp to photos), (core.backup.verify() as VerifyOutcome.Checked).result.counts)

  @Test
  fun phase1_upload() = phase("upload") {
    newUser()
    val photos = (1..5).associate { "$it.png" to png(it * 100_000) }
    for ((name, bytes) in photos) take(name, bytes, favorite = name == "2.png")
    val known = png()
    upload(known)
    take("known.png", known)
    open()
    val account = (core.sessions.state.value as SessionState.Active).session.account
    until("the camera") { core.device.albums(account).first().any { it.isCamera && it.count == 6 } }
    core.device.choose(account, core.device.albums(account).first().filter { it.isCamera }.associate { it.id to AlbumSelection.Selected })
    core.backup.choose(account, BackupSettings(enabled = true))
    // The emulator's cellular network costs.
    until("the network is in the way") { core.backup.stopped.value == Stop.Blocked(GlobalReason.NoUnmeteredNetwork) }
    assertEquals(1, count())
    core.backup.choose(account, BackupSettings(enabled = true, NetworkRules(photosOnMobileData = true)))
    Log.i(TAG, "6 photos backed up ${backedUp(6)} ms after it was switched on")
    for ((name, bytes) in photos) {
      val asset = asset(checkNotNull(find(bytes)) { "the server does not have the bytes of $name" })
      assertEquals(name, asset.getValue("originalFileName").jsonPrimitive.content)
      assertEquals("${name == "2.png"}", asset.getValue("isFavorite").jsonPrimitive.content)
    }
    assertEquals(6, count())
    val new = png()
    take("new.png", new)
    Log.i(TAG, "a new photo is on the server ${until("a new photo") { find(new) != null }} ms after it was taken")
    backedUp(7)
    assertVerified(7)
  }

  @Test
  fun phase2_edit() = phase("edit") {
    sameUser()
    open()
    backedUp(7)
    val before = checkNotNull(find(read("1.png")))
    val edited = png(50_000)
    write(uriOf("1.png"), edited)
    until("the edit") { find(edited) != null }
    val after = find(edited)!!
    until("the stack") { (asset(after)["stack"] as? JsonObject)?.get("primaryAssetId")?.jsonPrimitive?.content == after }
    assertEquals((asset(after)["stack"] as JsonObject)["id"], (asset(before)["stack"] as JsonObject)["id"])
    // Within the second, and as long as it was: the store does not tell, the upload does.
    val secret = png(20_000)
    val uri = take("secret.png", secret)
    write(uri, secret.clone().also { it[it.size - 1]++ })
    until("whichever it was") { find(read("secret.png")) != null }
    // Deleted for good elsewhere, it is uploaded again.
    val gone = find(read("2.png"))!!
    call("DELETE", "/assets", """{"ids":["$gone"],"force":true}""")
    until("uploaded again") { find(read("2.png")).let { it != null && it != gone } }
    backedUp(8)
    assertVerified(8)
  }

  /** Ends in the middle of an upload, as if the system had killed it. */
  @Test
  fun phase3_dies() = phase("dies") {
    sameUser()
    repeat(4) { take("large $it.png", png(30_000_000)) }
    open()
    until("half of an upload") { core.backup.uploading.value.values.any { it.sent > 10_000_000 } }
    Log.i(TAG, "killed at ${core.backup.uploading.value.values.map { it.sent }}")
    Process.killProcess(Process.myPid())
  }

  @Test
  fun phase4_after() = phase("after") {
    sameUser()
    open()
    Log.i(TAG, "after the kill all is backed up in ${backedUp(12)} ms")
    for (i in 0 until 4) assertTrue(find(read("large $i.png")) != null)
    assertVerified(12)
    // Each once: the edit and the photo it replaced are two.
    val versions = count()
    Log.i(TAG, "$versions assets")
    assertTrue("$versions", versions in 13..14)
  }

  private companion object {
    const val TAG = "GalleryBackup"
  }
}
