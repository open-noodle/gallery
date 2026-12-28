package de.opennoodle.gallery.app

import android.app.Activity
import android.app.Application
import android.app.UiAutomation
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.LinkedPhoto
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Collections
import java.util.UUID

/**
 * An HDR and an SDR photo in the viewer of the app as it is, on a server of the test's own whose previews keep the gain map, as Gallery v6's
 * do (#1475). An emulator's screen shows no HDR: this sees what the window asks for. On an emulator where nobody is signed in.
 */
class HdrPhotoOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val core by lazy { runBlocking { (context.applicationContext as GalleryApp).graph.core.await() } }
  private val viewer = UUID(7, 7).toString()
  private val hdr = UUID(1, 1).toString()
  private val sdr = UUID(1, 2).toString()
  private val web = MockWebServer()
  private var activity: MainActivity? = null

  private val at = "2024-01-12T12:00:00.000Z"

  private fun line(type: String, data: String) = """{"type":"$type","data":$data,"ack":"$type|1"}""" + "\n"

  private fun asset(id: String): String {
    val checksum = Base64.getEncoder().encodeToString(id.takeLast(20).toByteArray())
    return line("AssetV2", """{"id":"$id","ownerId":"$viewer","originalFileName":"$id.jpg","thumbhash":null,"checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"IMAGE","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":1200,"height":900,"isEdited":false,"createdAt":"$at"}""")
  }

  private fun jpeg(isHdr: Boolean): ByteArray = ByteArrayOutputStream().also { out ->
    val picture = createBitmap(1200, 900).apply { eraseColor(Color.GRAY) }
    if (isHdr) picture.gainmap = Gainmap(createBitmap(300, 225).apply { eraseColor(Color.WHITE) }).apply { setRatioMax(4f, 4f, 4f) }
    picture.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  private val server = object : Dispatcher() {
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    override fun dispatch(request: RecordedRequest): MockResponse = when {
      request.url.encodedPath == "/api/sync/stream" ->
        MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(asset(hdr) + asset(sdr) + line("SyncCompleteV1", "{}")).build()
      request.url.encodedPath == "/api/sync/ack" -> MockResponse(code = 204)
      request.url.pathSegments.last() == "thumbnail" ->
        MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body(Buffer().write(jpeg(isHdr = hdr in request.url.pathSegments))).build()
      else -> json("""{"res":"pong","id":"$viewer","major":6,"minor":0,"patch":0}""")
    }
  }

  @Before
  fun signIn() {
    // It turns the screen and changes a setting: never on somebody's phone.
    assumeTrue("not an emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
    assumeTrue("gain maps are read from Android 14 on", Build.VERSION.SDK_INT >= 34)
    assumeTrue("somebody is signed in", core.sessions.state.value is SessionState.SignedOut)
    web.dispatcher = server
    web.start()
    instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
    runBlocking {
      core.sessions.signIn(AccountKey(RemoteId.parse(viewer)!!, "here"), SessionSecret("${web.url("/api")}", "the-token-of-the-session", SignedInUser("Alice", "alice@test.local")))
      core.appSettings.change { it.copy(introduced = true, readOnly = false, viewer = it.viewer.copy(hdr = true)) }
      assertTrue(core.sync.sync())
    }
  }

  @After
  fun signOut() {
    instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    activity?.let { one -> instrumentation.runOnMainSync { one.finish() } }
    runBlocking {
      core.appSettings.change { it.copy(viewer = it.viewer.copy(hdr = false)) }
      core.sessions.signOut()
    }
    runCatching { web.close() }
  }

  private fun window(start: () -> Unit): MainActivity {
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    try {
      start()
      return instrumentation.waitForMonitorWithTimeout(monitor, 30_000) as MainActivity
    } finally {
      instrumentation.removeMonitor(monitor)
    }
  }

  private fun launch() {
    activity = window { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
  }

  private fun <T : Any> eventually(what: String, seconds: Int = 40, check: () -> T?): T {
    val until = SystemClock.uptimeMillis() + seconds * 1_000
    while (true) {
      check()?.let { return it }
      if (SystemClock.uptimeMillis() > until) throw AssertionError(what)
      Thread.sleep(50)
    }
  }

  private fun open(id: String) {
    val row = (runBlocking { core.timelines.linked(RemoteId.parse(id)!!) } as LinkedPhoto.Shown).row
    val stage = eventually("the viewer") { core.viewer }
    instrumentation.runOnMainSync { stage.open(TimelineScope.Main(), row) }
  }

  private fun mode(): Int {
    var mode = -1
    instrumentation.runOnMainSync { mode = activity!!.window.colorMode }
    return mode
  }

  private fun assertBecomes(mode: Int, what: String) {
    eventually(what, 15) { if (mode() == mode) true else null }
  }

  /** It is so, and still is a while later, when everything has been loaded. */
  private fun assertStays(mode: Int, what: String) {
    Thread.sleep(3_000)
    assertEquals(what, mode, mode())
  }

  @Test
  fun the_window_is_hdr_while_an_hdr_photo_is_open_also_after_a_turn() {
    launch()
    open(hdr)
    assertBecomes(ActivityInfo.COLOR_MODE_HDR, "HDR for the photo")
    val before = activity
    val drawn = Collections.synchronizedList(ArrayList<Int>())
    val watch = object : Application.ActivityLifecycleCallbacks {
      override fun onActivityCreated(one: Activity, state: Bundle?) = one.window.decorView.viewTreeObserver.addOnPreDrawListener { drawn += one.window.colorMode; true }
      override fun onActivityStarted(one: Activity) = Unit
      override fun onActivityResumed(one: Activity) = Unit
      override fun onActivityPaused(one: Activity) = Unit
      override fun onActivityStopped(one: Activity) = Unit
      override fun onActivitySaveInstanceState(one: Activity, state: Bundle) = Unit
      override fun onActivityDestroyed(one: Activity) = Unit
    }
    val app = context.applicationContext as Application
    app.registerActivityLifecycleCallbacks(watch)
    activity = window { instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90) }
    app.unregisterActivityLifecycleCallbacks(watch)
    assertTrue("another window", activity !== before)
    assertStays(ActivityInfo.COLOR_MODE_HDR, "HDR in the next window")
    assertEquals("to its end, the old window", ActivityInfo.COLOR_MODE_HDR, before!!.window.colorMode)
    assertTrue("the next one was drawn", drawn.isNotEmpty())
    assertEquals("in every frame of the next one", setOf(ActivityInfo.COLOR_MODE_HDR), drawn.toSet())
    instrumentation.runOnMainSync { core.viewer!!.close() }
    assertBecomes(ActivityInfo.COLOR_MODE_DEFAULT, "as before once it is closed")
  }

  @Test
  fun an_sdr_photo_or_the_setting_off_leaves_it() {
    launch()
    open(sdr)
    assertStays(ActivityInfo.COLOR_MODE_DEFAULT, "an SDR photo")
    core.appSettings.change { it.copy(viewer = it.viewer.copy(hdr = false)) }
    open(hdr)
    assertStays(ActivityInfo.COLOR_MODE_DEFAULT, "the setting is off")
  }
}
