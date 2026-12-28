package de.opennoodle.gallery.app

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A video in the viewer of the app as it is, on a server of the test's own, while the screen turns: the real player goes on in the
 * next window (#1480). On an emulator where nobody is signed in.
 */
class VideoRotationOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val core by lazy { runBlocking { (context.applicationContext as GalleryApp).graph.core.await() } }
  private val viewer = UUID(7, 7).toString()
  private val film = UUID(1, 1).toString()
  private val web = MockWebServer()
  private val asked = AtomicInteger()
  private val bytes = instrumentation.context.assets.open("turning.mp4").use { it.readBytes() }
  private var activity: MainActivity? = null
  private var isTurned = false

  private val at = "2024-01-12T12:00:00.000Z"

  private fun line(type: String, data: String) = """{"type":"$type","data":$data,"ack":"$type|1"}""" + "\n"

  private fun stream(): String {
    val checksum = Base64.getEncoder().encodeToString("a checksum of twenty".toByteArray().copyOf(20))
    return line("AssetV2", """{"id":"$film","ownerId":"$viewer","originalFileName":"turning.mp4","thumbhash":null,"checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"VIDEO","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":160,"height":120,"isEdited":false,"createdAt":"$at"}""") +
      line("SyncCompleteV1", "{}")
  }

  private val poster: ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(1200, 900).apply { eraseColor(Color.DKGRAY) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  private val server = object : Dispatcher() {
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    override fun dispatch(request: RecordedRequest): MockResponse = when {
      request.url.encodedPath == "/api/sync/stream" -> MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(stream()).build()
      request.url.encodedPath == "/api/sync/ack" -> MockResponse(code = 204)
      request.url.pathSegments.last() == "thumbnail" -> MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body(Buffer().write(poster)).build()
      "video" in request.url.pathSegments -> {
        asked.incrementAndGet()
        MockResponse.Builder().addHeader("Content-Type", "video/mp4").body(Buffer().write(bytes)).build()
      }
      else -> json("""{"res":"pong","id":"$viewer","major":5,"minor":12,"patch":0}""")
    }
  }

  @Before
  fun signIn() {
    // It turns the screen and changes a setting: never on somebody's phone.
    assumeTrue("not an emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
    assumeTrue("somebody is signed in", core.sessions.state.value is SessionState.SignedOut)
    // Android explains the first full screen of a new emulator, over the video.
    instrumentation.uiAutomation.executeShellCommand("settings put secure immersive_mode_confirmations confirmed").close()
    web.dispatcher = server
    web.start()
    instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
    runBlocking {
      core.sessions.signIn(AccountKey(RemoteId.parse(viewer)!!, "here"), SessionSecret("${web.url("/api")}", "the-token-of-the-session", SignedInUser("Alice", "alice@test.local")))
      core.appSettings.change { it.copy(introduced = true, readOnly = false, viewer = it.viewer.copy(autoplay = true, loop = false)) }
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

  /** What [start] brings to the front. Not startActivitySync: it waits until nothing moves, and a video moves. */
  private fun window(start: () -> Unit): MainActivity {
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    try {
      start()
      return instrumentation.waitForMonitorWithTimeout(monitor, 30_000) as MainActivity
    } finally {
      instrumentation.removeMonitor(monitor)
    }
  }

  /** Opened as the Photos tab opens a tile. */
  private fun openFilm() {
    activity = window { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    val row = (runBlocking { core.timelines.linked(RemoteId.parse(film)!!) } as LinkedPhoto.Shown).row
    val stage = eventually("the viewer") { core.viewer }
    instrumentation.runOnMainSync { stage.open(TimelineScope.Main(), row) }
    eventually("the video plays") { if (state().position > 0) true else null }
  }

  /** The screen turns, and back the next time: the window goes and another comes. */
  private fun turn() {
    val before = activity!!
    isTurned = !isTurned
    activity = window { instrumentation.uiAutomation.setRotation(if (isTurned) UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0) }
    assertTrue("another window", activity !== before)
  }

  private fun nodes(of: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> =
    if (of == null) emptySequence() else sequenceOf(of) + (0 until of.childCount).asSequence().flatMap { nodes(of.getChild(it)) }

  private fun find(tag: String): AccessibilityNodeInfo? = nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull { it.viewIdResourceName == tag && it.isVisibleToUser }

  private fun <T : Any> eventually(what: String, seconds: Int = 40, check: () -> T?): T {
    val until = SystemClock.uptimeMillis() + seconds * 1_000
    while (true) {
      check()?.let { return it }
      if (SystemClock.uptimeMillis() > until) {
        throw AssertionError("$what: ${nodes(instrumentation.uiAutomation.rootInActiveWindow).mapNotNull { it.viewIdResourceName ?: it.text }.toList()}")
      }
      Thread.sleep(50)
    }
  }

  private fun tap(x: Float, y: Float) {
    val down = SystemClock.uptimeMillis()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
      val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
      instrumentation.uiAutomation.injectInputEvent(event, true)
      Thread.sleep(60)
    }
  }

  private fun tap(node: AccessibilityNodeInfo) {
    val bounds = Rect().also { node.getBoundsInScreen(it) }
    tap(bounds.exactCenterX(), bounds.exactCenterY())
  }

  /** Where the video says it is, whether it plays, and when that was read. */
  private data class State(val position: Long, val plays: Boolean, val at: Long)

  /** Read from the bars; a video opens without them, and a tap brings them. */
  private fun state(): State = eventually("the video's bars") {
    val seek = find("viewer-seek")
    val play = find("viewer-play")
    if (seek == null || play == null) {
      find("viewer-pages")?.let(::tap)
      Thread.sleep(500)
      null
    } else {
      seek.refresh()
      play.refresh()
      State(seek.rangeInfo.current.toLong(), "${play.contentDescription}" == "Pause", SystemClock.elapsedRealtime())
    }
  }

  private fun surfaces(of: View): List<SurfaceView> =
    if (of is SurfaceView) listOf(of) else if (of is ViewGroup) (0 until of.childCount).flatMap { surfaces(of.getChildAt(it)) } else emptyList()

  /** Whether the video's own view has a picture in it: its test card is bright, and an empty view is not. */
  private fun hasPicture(): Boolean {
    val picture = createBitmap(16, 12)
    val copied = CompletableFuture<Int>()
    instrumentation.runOnMainSync {
      val from = surfaces(activity!!.window.decorView).singleOrNull()?.takeIf { it.holder.surface.isValid }
      if (from == null) copied.complete(PixelCopy.ERROR_SOURCE_NO_DATA) else PixelCopy.request(from, picture, copied::complete, Handler(Looper.getMainLooper()))
    }
    if (copied.get(5, TimeUnit.SECONDS) != PixelCopy.SUCCESS) return false
    return (0 until 16).any { x -> (0 until 12).any { y -> Color.luminance(picture.getPixel(x, y)) > .3f } }
  }

  private fun assertPictured() {
    eventually("its picture is in the new window", 5) { if (hasPicture()) true else null }
  }

  private fun assertGoesOn(before: State) {
    val after = state()
    val time = after.at - before.at
    val moved = after.position - before.position
    println("a turn: $time ms went by, the video moved $moved ms")
    assertTrue("$before $after", after.plays)
    assertTrue("$time ms went by, the video moved $moved ms: $before $after", moved in time - BEHIND_MS..time + BEHIND_MS)
  }

  @Test
  fun a_playing_video_goes_on() {
    openFilm()
    eventually("three seconds of it") { if (state().position > 3_000) true else null }
    repeat(2) {
      val before = state()
      turn()
      assertGoesOn(before)
      assertPictured()
    }
    assertEquals("nothing is loaded again", 1, asked.get())
  }

  @Test
  fun a_paused_video_stays_where_it_is() {
    openFilm()
    eventually("three seconds of it") { if (state().position > 3_000) true else null }
    tap(eventually("the button") { find("viewer-play") })
    eventually("it pauses") { if (state().plays) null else true }
    Thread.sleep(500)
    val before = state()
    turn()
    val after = state()
    assertTrue("$before $after", !after.plays && after.position in before.position - 100..before.position + 100)
    assertPictured()
    assertEquals("nothing is loaded again", 1, asked.get())
    tap(eventually("the button") { find("viewer-play") })
    eventually("it plays on from there") { state().takeIf { it.plays && it.position in before.position + 200..before.position + 5_000 } }
  }

  private companion object {
    /** What reading it through the screen may be off by, and the most a turn may cost. */
    const val BEHIND_MS = 700L
  }
}
