package de.opennoodle.gallery.app

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowInsets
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
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * A video and its details as they reach the screen while their page moves (#1532): the video has a surface of its own, which has to move in the
 * same frame. The video is red, its poster blue, so that the one can't be taken for the other. On an emulator where nobody is signed in.
 */
class VideoDetailsOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val core by lazy { runBlocking { (context.applicationContext as GalleryApp).graph.core.await() } }
  private val viewer = UUID(7, 7).toString()
  private val film = UUID(1, 1).toString()
  private val web = MockWebServer()

  // 8 bit: the emulator draws a part of an HDR video wrong.
  private val bytes = instrumentation.context.assets.open("red.mp4").use { it.readBytes() }
  private var activity: MainActivity? = null
  private val at = "2024-01-12T12:00:00.000Z"

  private fun line(type: String, data: String) = """{"type":"$type","data":$data,"ack":"$type|1"}""" + "\n"

  private fun stream(): String {
    val checksum = Base64.getEncoder().encodeToString("a checksum of twenty".toByteArray().copyOf(20))
    return line("AssetV2", """{"id":"$film","ownerId":"$viewer","originalFileName":"red.mp4","thumbhash":null,"checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"VIDEO","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":128,"height":96,"isEdited":false,"createdAt":"$at"}""") +
      line("SyncCompleteV1", "{}")
  }

  private val poster: ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(1200, 900).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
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
    assumeTrue("somebody is signed in", core.sessions.state.value is SessionState.SignedOut)
    // Android explains the first full screen of a new emulator, over the video.
    shell("settings put secure immersive_mode_confirmations confirmed")
    web.dispatcher = server
    web.start()
    instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
    runBlocking {
      core.sessions.signIn(AccountKey(RemoteId.parse(viewer)!!, "here"), SessionSecret("${web.url("/api")}", "the-token-of-the-session", SignedInUser("Alice", "alice@test.local")))
      core.appSettings.change { it.copy(introduced = true, readOnly = false, viewer = it.viewer.copy(autoplay = true, loop = true)) }
      assertTrue(core.sync.sync())
    }
  }

  @After
  fun signOut() {
    instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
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

  /** What a column beside the middle shows, clear of the clock and of the details' handle, from the top down: each color and how many pixels of it. */
  private fun column(): List<Pair<Kind, Int>> {
    val shot = instrumentation.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
    val pixels = IntArray(shot.height).also { shot.getPixels(it, 0, 1, shot.width * 2 / 5, 0, 1, shot.height) }
    val runs = ArrayList<Pair<Kind, Int>>()
    for (color in pixels) {
      val kind = kind(color)
      if (runs.lastOrNull()?.first == kind) runs[runs.size - 1] = kind to runs.last().second + 1 else runs += kind to 1
    }
    return runs
  }

  private enum class Kind { Video, Poster, Other }

  private fun kind(color: Int) = when {
    // Under the strip behind the status bar it is darker.
    Color.red(color) > 80 && Color.green(color) < 60 && Color.blue(color) < 60 -> Kind.Video
    Color.blue(color) > 150 && Color.red(color) < 90 && Color.green(color) < 90 -> Kind.Poster
    else -> Kind.Other
  }

  private fun inject(action: Int, down: Long, y: Float) {
    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, screen.first / 2f, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
    instrumentation.uiAutomation.injectInputEvent(event, false)
    event.recycle()
  }

  private val screen by lazy { instrumentation.uiAutomation.takeScreenshot().let { it.width to it.height } }

  /** Screenshots taken while a finger goes through [ys], shares of the screen's height, and until [after] later. */
  private fun during(vararg ys: Float, steps: Int = 90, after: Long = 700): List<List<Pair<Kind, Int>>> {
    val height = screen.second
    val finger = thread {
      val down = SystemClock.uptimeMillis()
      inject(MotionEvent.ACTION_DOWN, down, ys[0] * height)
      for ((from, to) in ys.toList().zipWithNext()) for (step in 1..steps) {
        Thread.sleep(16)
        inject(MotionEvent.ACTION_MOVE, down, (from + (to - from) * step / steps) * height)
      }
      inject(MotionEvent.ACTION_UP, down, ys.last() * height)
    }
    val seen = ArrayList<List<Pair<Kind, Int>>>()
    var until = Long.MAX_VALUE
    while (SystemClock.uptimeMillis() < until) {
      seen += column()
      if (until == Long.MAX_VALUE && !finger.isAlive) until = SystemClock.uptimeMillis() + after
    }
    return seen
  }

  /** How high the video is seen, and how much of it and of the page below it is missing. */
  private fun video(runs: List<Pair<Kind, Int>>): Pair<Int, Int> {
    val first = runs.indexOfFirst { it.first == Kind.Video }
    val last = runs.indexOfLast { it.first == Kind.Video }
    if (first < 0) return 0 to 0
    return runs[first].second to runs.subList(first, last + 1).drop(1).sumOf { it.second }
  }

  /** Where the video was seen to begin: a slow machine takes few pictures of one movement. */
  private val places = HashSet<Int>()

  private fun assertWhole(shots: List<List<Pair<Kind, Int>>>, height: Int) {
    places += shots.map { runs -> runs.takeWhile { it.first != Kind.Video }.sumOf { it.second } }
    val covered = (24 * context.resources.displayMetrics.density).toInt()
    for (runs in shots) {
      assertTrue("no still picture: $runs", runs.none { it.first == Kind.Poster })
      val (seen, holes) = video(runs)
      assertEquals("in one piece: $runs", 0, holes)
      // The details cover its lowest 24 dp, or less while they fade in. A surface that lags behind leaves more of it behind them, or a gap.
      assertTrue("$seen of $height, $covered covered: $runs", seen in height - covered - 2..height + 2)
    }
  }

  private fun hasStatusBar(): Boolean {
    var isShown = false
    instrumentation.runOnMainSync { isShown = activity!!.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.statusBars()) }
    return isShown
  }

  @Test
  fun its_details_open_and_close_with_the_video_in_one_piece() {
    openFilm()
    val height = eventually("the video is seen over its poster") {
      column().let { runs -> video(runs).first.takeIf { it > screen.second / 5 && runs.none { run -> run.first == Kind.Poster } } }
    }
    // A video opens without the bars.
    eventually("no status bar") { true.takeIf { !hasStatusBar() } }
    assertWhole(during(.75f, .5f), height)
    eventually("the status bar over its details") { true.takeIf { hasStatusBar() } }
    assertWhole(during(.5f, .4f, .6f, .45f), height)
    assertWhole(during(.4f, .8f), height)
    eventually("closed, it is where it was") { true.takeIf { abs(video(column()).first - height) <= 2 } }
    eventually("and the status bar is away again") { true.takeIf { !hasStatusBar() } }
    assertTrue("it was seen while it moved: $places", places.size > 8)
  }
}
