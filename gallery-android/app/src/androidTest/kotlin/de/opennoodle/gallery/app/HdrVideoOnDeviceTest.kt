package de.opennoodle.gallery.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.DataSpace
import android.os.Build
import android.os.ParcelFileDescriptor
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID

/**
 * An HDR video in the viewer of the app as it is, on a server of the test's own (#1475). An emulator's screen shows no HDR: this sees what is
 * handed to the system. The video is green and its poster red. On an emulator where nobody is signed in.
 */
class HdrVideoOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val core by lazy { runBlocking { (context.applicationContext as GalleryApp).graph.core.await() } }
  private val viewer = UUID(7, 7).toString()
  private val film = UUID(1, 1).toString()
  private val web = MockWebServer()

  // AV1, which Android decodes itself: the emulator's own HEVC decoder knows no 10 bit.
  private val bytes = instrumentation.context.assets.open("hlg.mp4").use { it.readBytes() }
  private var activity: MainActivity? = null
  private val at = "2024-01-12T12:00:00.000Z"

  private fun line(type: String, data: String) = """{"type":"$type","data":$data,"ack":"$type|1"}""" + "\n"

  private fun stream(): String {
    val checksum = Base64.getEncoder().encodeToString("a checksum of twenty".toByteArray().copyOf(20))
    return line("AssetV2", """{"id":"$film","ownerId":"$viewer","originalFileName":"hlg.mp4","thumbhash":null,"checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"VIDEO","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":160,"height":120,"isEdited":false,"createdAt":"$at"}""") +
      line("SyncCompleteV1", "{}")
  }

  private val poster: ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(1200, 900).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  private val server = object : Dispatcher() {
    private fun file(type: String, of: ByteArray) = MockResponse.Builder().addHeader("Content-Type", type).body(Buffer().write(of)).build()

    override fun dispatch(request: RecordedRequest): MockResponse = when {
      request.url.encodedPath == "/api/sync/stream" -> file("application/jsonlines+json", stream().toByteArray())
      request.url.encodedPath == "/api/sync/ack" -> MockResponse(code = 204)
      request.url.pathSegments.last() == "thumbnail" -> file("image/jpeg", poster)
      "video" in request.url.pathSegments -> file("video/mp4", bytes)
      else -> file("application/json", """{"res":"pong","id":"$viewer","major":5,"minor":12,"patch":0}""".toByteArray())
    }
  }

  @Before
  fun signIn() {
    // It changes a setting: never on somebody's phone.
    assumeTrue("not an emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
    assumeTrue("HDR videos show from Android 14 on", Build.VERSION.SDK_INT >= 34)
    assumeTrue("somebody is signed in", core.sessions.state.value is SessionState.SignedOut)
    // Android explains the first full screen of a new emulator, over the video.
    shell("settings put secure immersive_mode_confirmations confirmed")
    web.dispatcher = server
    web.start()
    runBlocking {
      core.sessions.signIn(AccountKey(RemoteId.parse(viewer)!!, "here"), SessionSecret("${web.url("/api")}", "the-token-of-the-session", SignedInUser("Alice", "alice@test.local")))
      core.appSettings.change { it.copy(introduced = true, readOnly = false, viewer = it.viewer.copy(autoplay = true, loop = true)) }
      assertTrue(core.sync.sync())
    }
  }

  @After
  fun signOut() {
    activity?.let { one -> instrumentation.runOnMainSync { one.finish() } }
    runBlocking { core.sessions.signOut() }
    runCatching { web.close() }
  }

  private fun shell(command: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.reader().readText() }

  /** Not startActivitySync: it waits until nothing moves, and a video moves. */
  private fun openFilm() {
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    try {
      context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      activity = instrumentation.waitForMonitorWithTimeout(monitor, 30_000) as MainActivity
    } finally {
      instrumentation.removeMonitor(monitor)
    }
    val row = (runBlocking { core.timelines.linked(RemoteId.parse(film)!!) } as LinkedPhoto.Shown).row
    val stage = eventually("the viewer") { core.viewer }
    instrumentation.runOnMainSync { stage.open(TimelineScope.Main(), row) }
  }

  private fun <T : Any> eventually(what: String, check: () -> T?): T {
    val until = SystemClock.uptimeMillis() + 20_000
    while (true) {
      check()?.let { return it }
      if (SystemClock.uptimeMillis() > until) throw AssertionError(what)
      Thread.sleep(100)
    }
  }

  /** What the middle of the screen shows. */
  private fun middle(): Int {
    val shot = instrumentation.uiAutomation.takeScreenshot() ?: return Color.TRANSPARENT
    return shot.copy(Bitmap.Config.ARGB_8888, false).let { it.getPixel(it.width / 2, it.height / 2) }
  }

  /** The transfer functions of the pictures the app's own layer for the video holds, as the compositor has them. */
  private fun transfers(): Set<Int> = Regex("""SurfaceView\[${Regex.escape(context.packageName)}/.*dataspace: 0x([0-9a-f]+)""")
    .findAll(shell("dumpsys SurfaceFlinger")).map { DataSpace.getTransfer(it.groupValues[1].toLong(16).toInt()) }.toSet()

  @Test
  fun an_HDR_video_reaches_the_screen_as_HDR() {
    openFilm()
    eventually("the video is seen over its poster") { middle().takeIf { Color.green(it) > 80 && Color.red(it) < 60 } }
    eventually("its pictures are HLG") { true.takeIf { DataSpace.TRANSFER_HLG in transfers() } }
  }
}
