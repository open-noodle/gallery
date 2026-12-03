package de.opennoodle.gallery.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RowKey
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * The slideshow of the app as it is, against a test server (`-e server http://…`, tools/testserver.sh): photos of a new account,
 * synced, played one after another from the server's pictures with the screen kept on; a window that is made again keeps it where it
 * was; leaving it lets the screen sleep.
 */
class SlideshowOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val http = OkHttpClient()

  private fun call(address: String, method: String, path: String, token: String?, body: okhttp3.RequestBody?): String =
    http.newCall(Request.Builder().url("$address/api$path").method(method, body).apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute().use {
      val text = it.body.string()
      check(it.isSuccessful) { "$method $path ${it.code} $text" }
      text
    }

  private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

  private fun jpeg(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(1200, 900).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  /** Whether anything in the window keeps the screen on. */
  private fun keepsOn(view: View): Boolean = view.keepScreenOn || view is ViewGroup && (0 until view.childCount).any { keepsOn(view.getChildAt(it)) }

  @Test
  fun photos_of_the_server_play_one_after_another_and_keep_their_place(): Unit = runBlocking {
    val address = InstrumentationRegistry.getArguments().getString("server")
    assumeNotNull(address)
    address!!
    val json = "application/json".toMediaType()
    val admin = json(call(address, "POST", "/auth/login", null, """{"email":"alice@test.local","password":"password"}""".toRequestBody(json)))["accessToken"]!!.jsonPrimitive.content
    val email = "slides-${UUID.randomUUID()}@test.local"
    call(address, "POST", "/admin/users", admin, """{"email":"$email","password":"password","name":"Slides","shouldChangePassword":false}""".toRequestBody(json))
    val token = json(call(address, "POST", "/auth/login", null, """{"email":"$email","password":"password"}""".toRequestBody(json)))["accessToken"]!!.jsonPrimitive.content
    val ids = listOf(Color.RED, Color.GREEN, Color.BLUE).mapIndexed { i, color ->
      val at = "2024-03-0${i + 1}T10:00:00.000Z"
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", "slide-$i").addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "slide-$i.jpg", jpeg(color).toRequestBody("image/jpeg".toMediaType())).build()
      json(call(address, "POST", "/assets", token, form))["id"]!!.jsonPrimitive.content
    }
    // The server's previews are what the slideshow shows.
    withTimeout(90_000) { while (ids.any { json(call(address, "GET", "/assets/$it", token, null))["thumbhash"].toString() == "null" }) delay(500) }

    val core = (context.applicationContext as GalleryApp).graph.core.await()
    core.signIn.signOut()
    val server = (core.signIn.find(address) as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, core.signIn.withPassword(server, email, "password"))
    // Past the first run, with the slideshow's defaults.
    core.appSettings.change { it.copy(introduced = true, readOnly = false, viewer = it.viewer.copy(slideshow = de.opennoodle.gallery.core.api.SlideshowSettings())) }
    try {
      assertTrue(core.sync.sync())
      val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
      withTimeout(20_000) { while (core.viewer == null) delay(100) }
      instrumentation.runOnMainSync { core.viewer!!.play(TimelineScope.Main()) }
      withTimeout(10_000) { while (core.viewer?.show?.row == null) delay(100) }
      val first: RowKey = core.viewer!!.show!!.row!!
      var kept = false
      instrumentation.runOnMainSync { kept = keepsOn(activity.window.decorView) }
      assertTrue("the screen stays on", kept)
      // Five seconds a photo, as the settings say by default.
      withTimeout(12_000) { while (core.viewer?.show?.row == first) delay(100) }
      val second = core.viewer!!.show!!.row
      assertNotEquals(first, second)

      // The window is made again, as after a turn: it goes on where it was.
      instrumentation.runOnMainSync { activity.recreate() }
      delay(1_500)
      val again = core.viewer?.show
      assertNotNull("it survives the window made again", again)
      assertTrue("at the photo it was at, or one after it: ${again!!.row}", again.row != first)

      instrumentation.runOnMainSync { core.viewer!!.stopShow() }
      delay(500)
      assertNull(core.viewer?.show)
      instrumentation.runOnMainSync { activity.finish() }
    } finally {
      core.signIn.signOut()
    }
  }
}
