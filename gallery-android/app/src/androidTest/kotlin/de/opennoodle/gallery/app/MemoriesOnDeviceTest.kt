package de.opennoodle.gallery.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Memories of the app as it is, on a server of the test's own: the list, the player with a real film through the session, a window that
 * turns, back, links, and a server that goes away. On an emulator where nobody is signed in.
 */
class MemoriesOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as GalleryApp
  private val core by lazy { runBlocking { app.graph.core.await() } }
  private val viewer = UUID(7, 7).toString()
  private val web = MockWebServer()
  private val requests = CopyOnWriteArrayList<RecordedRequest>()
  private val film = instrumentation.context.assets.open("red.mp4").use { it.readBytes() }
  private var activity: MainActivity? = null

  private fun id(i: Int) = UUID(1, i.toLong())

  private val at = "2024-01-12T12:00:00.000Z"
  private fun type(i: Int) = if (i == FILM) "VIDEO" else "IMAGE"

  private fun asset(i: Int): String {
    val checksum = Base64.getEncoder().encodeToString("checksum $i of twenty".toByteArray().copyOf(20))
    return line("AssetV2", """{"id":"${id(i)}","ownerId":"$viewer","originalFileName":"IMG_$i.jpg","thumbhash":null,"checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"${type(i)}","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":1200,"height":1600,"isEdited":false,"createdAt":"$at"}""")
  }

  private fun line(type: String, data: String) = """{"type":"$type","data":$data,"ack":"$type|1"}""" + "\n"

  private fun stream() = (0 until PHOTOS).joinToString("", transform = ::asset) +
    line("MemoryV1", """{"id":"${id(OWN)}","createdAt":"$at","updatedAt":"$at","deletedAt":null,"ownerId":"$viewer","type":"on_this_day","data":{"year":2020},"isSaved":false,"memoryAt":"$at","seenAt":null,"showAt":null,"hideAt":null}""") +
    line("MemoryToAssetV1", """{"memoryId":"${id(OWN)}","assetId":"${id(0)}"}""") + line("MemoryToAssetV1", """{"memoryId":"${id(OWN)}","assetId":"${id(1)}"}""") +
    line("SyncCompleteV1", "{}")

  private fun memory(i: Int, vararg assets: Int) =
    """{"id":"${id(i)}","ownerId":"$viewer","type":"on_this_day","data":{"year":2020},"memoryAt":"$at","isSaved":false,"assets":[${assets.joinToString(",") { """{"id":"${id(it)}","ownerId":"$viewer","type":"${type(it)}","originalFileName":"IMG_$it.jpg","fileCreatedAt":"$at","localDateTime":"$at","width":1200,"height":1600,"visibility":"timeline"}""" }}]}"""

  private val memories get() = "[${memory(OWN, 0, 1)},${memory(FILMED, FILM, 2)}]"

  private fun jpeg(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(1200, 1600).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  private val server = object : Dispatcher() {
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    override fun dispatch(request: RecordedRequest): MockResponse {
      requests += request
      val path = request.url.encodedPath
      val last = request.url.pathSegments.last()
      return when {
        path == "/api/sync/stream" -> MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(stream()).build()
        path == "/api/memories/statistics" -> json("""{"total":2}""")
        path == "/api/memories" -> json(memories)
        last == "thumbnail" -> MockResponse.Builder().addHeader("Content-Type", "image/jpeg")
          .body(Buffer().write(jpeg(colors[UUID.fromString(request.url.pathSegments[2]).leastSignificantBits.toInt() % colors.size]))).build()
        last == "playback" -> MockResponse.Builder().addHeader("Content-Type", "video/mp4").body(Buffer().write(film)).build()
        path == "/api/sync/ack" -> MockResponse(code = 204)
        else -> json("""{"res":"pong","id":"$viewer","major":5,"minor":12,"patch":0}""")
      }
    }
  }

  @Before
  fun signIn() {
    assumeTrue("somebody is signed in", core.sessions.state.value is SessionState.SignedOut)
    web.dispatcher = server
    web.start()
    runBlocking {
      core.sessions.signIn(AccountKey(RemoteId.parse(viewer)!!, "here"), SessionSecret("${web.url("/api")}", TOKEN, SignedInUser("Alice", "alice@test.local")))
      assertTrue(core.sync.sync())
    }
  }

  @After
  fun signOut() {
    activity?.let { one -> instrumentation.runOnMainSync { one.finish() } }
    runBlocking { core.sessions.signOut() }
    runCatching { web.close() }
  }

  private fun open(link: String? = null) {
    val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (link != null) intent.setAction(Intent.ACTION_VIEW).setData(link.toUri())
    // Not startActivitySync: it waits until nothing moves, and a memory moves until its end.
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    context.startActivity(intent)
    activity = instrumentation.waitForMonitorWithTimeout(monitor, 30_000) as MainActivity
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
      Thread.sleep(100)
    }
  }

  private fun tag(tag: String) = eventually(tag) { find(tag) }
  private fun gone(tag: String) = eventually("$tag goes") { if (find(tag) == null) true else null }

  private fun tap(tag: String) {
    val bounds = Rect().also { tag(tag).getBoundsInScreen(it) }
    touch(MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), SystemClock.uptimeMillis()).let { down ->
      Thread.sleep(60)
      touch(MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY(), down)
    }
  }

  private fun touch(action: Int, x: Float, y: Float, down: Long): Long {
    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
    instrumentation.uiAutomation.injectInputEvent(event, true)
    return down
  }

  private fun drag(fromY: Float, toY: Float) {
    val screen = context.resources.displayMetrics
    val x = screen.widthPixels / 2f
    val down = touch(MotionEvent.ACTION_DOWN, x, screen.heightPixels * fromY, SystemClock.uptimeMillis())
    for (i in 1..20) {
      Thread.sleep(16)
      touch(MotionEvent.ACTION_MOVE, x, screen.heightPixels * (fromY + (toY - fromY) * i / 20), down)
    }
    touch(MotionEvent.ACTION_UP, x, screen.heightPixels * toY, down)
  }

  private fun label() = find("memory-player")?.contentDescription?.toString().orEmpty()

  private fun seen(name: String) = File(context.cacheDir, "memories-seen").apply { mkdirs() }.resolve("$name.png").outputStream()
    .use { out -> instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, out) }

  private fun list() {
    open()
    tap("tab:Library")
    tap("library:memories")
    tag("memory:${id(OWN)}")
  }

  @Test
  fun it_opens_from_the_list_goes_on_by_itself_and_goes_back_into_its_card() {
    list()
    seen("list")
    tap("memory:${id(OWN)}")
    eventually("the first photo") { if ("Photo 1 of 2" in label()) true else null }
    Thread.sleep(1_500)
    seen("player")
    eventually("the second by itself", 8) { if ("Photo 2 of 2" in label()) true else null }
    drag(.4f, .75f)
    gone("memory-player")
    tag("memory:${id(OWN)}")
    for (request in requests) assertFalse("${request.url}", TOKEN in "${request.url}")
  }

  @Test
  fun a_film_is_played_to_its_end_through_the_session() {
    list()
    tap("memory:${id(FILMED)}")
    eventually("the film is asked for") { requests.firstOrNull { it.url.encodedPath == "/api/assets/${id(FILM)}/video/playback" } }
      .let { assertEquals("as everything else is", requests.first { it.url.encodedPath == "/api/memories" }.headers["x-immich-user-token"] ?: "", it.headers["x-immich-user-token"] ?: "") }
    tag("memory-sound")
    Thread.sleep(400)
    seen("film")
    eventually("its end leads on", 30) { if ("Photo 2 of 2" in label()) true else null }
    assertEquals("nothing is said to be missing", null, nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull { "needs the server" in "${it.text}" })
  }

  @Test
  fun a_window_that_turns_keeps_it_open() {
    list()
    tap("memory:${id(FILMED)}")
    tag("memory-player")
    eventually("landed") { find("memory-pause") }
    tap("memory-pause")
    val before = label()
    instrumentation.runOnMainSync { activity!!.recreate() }
    eventually("open again: $before ${label()}") { if (label().isNotEmpty()) true else null }
    instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
    gone("memory-player")
    tag("memory:${id(OWN)}")
  }

  @Test
  fun a_link_opens_one_that_was_synced_and_says_when_it_is_not() {
    open("noodle-gallery://memory?id=${id(OWN)}")
    eventually("open") { if ("Photo 1 of 2" in label()) true else null }
    instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
    gone("memory-player")
    instrumentation.runOnMainSync { activity!!.finish() }
    open("immich://memory?id=${id(77)}")
    tag("memory-missing")
    instrumentation.runOnMainSync { activity!!.finish() }
    open("immich://memory")
    eventually("today's") { if (label().isNotEmpty()) true else null }
  }

  @Test
  fun without_the_server_what_was_loaded_is_there_and_a_film_is_a_picture() {
    list()
    tap("memory:${id(OWN)}")
    eventually("open") { if ("Photo 1 of 2" in label()) true else null }
    // Playing, it would take its buttons away meanwhile.
    tap("memory-pause")
    Thread.sleep(2_000)
    tap("memory-close")
    gone("memory-player")
    web.close()
    runBlocking { core.connection.check() }
    tag("offline")
    tap("memory:${id(OWN)}")
    eventually("open") { if ("Photo 1 of 2" in label()) true else null }
    tag("memory-offline")
    tap("memory-pause")
    Thread.sleep(1_200)
    seen("offline")
    tap("memory-close")
    gone("memory-player")
    tap("memory:${id(FILMED)}")
    eventually("said") { nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull { "needs the server" in "${it.text}" } }
  }

  private companion object {
    const val TOKEN = "the-token-of-the-session"
    const val PHOTOS = 4
    const val FILM = 3
    const val OWN = 90
    const val FILMED = 91
    val colors = listOf(Color.rgb(200, 40, 40), Color.rgb(40, 160, 60), Color.rgb(40, 80, 200), Color.rgb(220, 180, 40))
  }
}
