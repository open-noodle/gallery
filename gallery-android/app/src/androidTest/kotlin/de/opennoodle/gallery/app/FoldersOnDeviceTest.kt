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
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.FolderOrder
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
 * The folders of the app as it is, from Library down to a folder's photos and back by its crumbs, with the order kept over a window that
 * is made anew and a server that goes away. The server answers as `contracts/folders` recorded. On an emulator where nobody is signed in.
 */
class FoldersOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as GalleryApp
  private val core by lazy { runBlocking { app.graph.core.await() } }
  private val viewer = UUID(7, 7).toString()
  private val web = MockWebServer()
  private val requests = CopyOnWriteArrayList<RecordedRequest>()
  private var activity: MainActivity? = null

  private fun id(i: Int) = UUID(1, i.toLong())

  private val at = "2024-01-12T12:00:00.000Z"

  private fun asset(i: Int): String {
    val checksum = Base64.getEncoder().encodeToString("checksum $i of twenty".toByteArray().copyOf(20))
    return line("AssetV2", """{"id":"${id(i)}","ownerId":"$viewer","originalFileName":"IMG_$i.jpg","thumbhash":null,"checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"IMAGE","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":1200,"height":1600,"isEdited":false,"createdAt":"$at"}""")
  }

  private fun line(type: String, data: String) = """{"type":"$type","data":$data,"ack":"$type|1"}""" + "\n"

  private fun stream() = (0 until PHOTOS).joinToString("", transform = ::asset) + line("SyncCompleteV1", "{}")

  private fun photos(vararg i: Int) = i.joinToString(",", "[", "]") { """{"id":"${id(it)}","ownerId":"$viewer","type":"IMAGE","originalPath":"/data/upload/$viewer/ab/cd/$it.jpg","visibility":"timeline"}""" }

  private fun jpeg(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(300, 400).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  private val server = object : Dispatcher() {
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    override fun dispatch(request: RecordedRequest): MockResponse {
      requests += request
      val path = request.url.encodedPath
      val last = request.url.pathSegments.last()
      return when {
        path == "/api/sync/stream" -> MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(stream()).build()
        path == "/api/view/folder/unique-paths" -> json("""["/data/upload/$viewer/ab/cd","/data/upload/$viewer/ab/ef"]""")
        // As the app asks: without the leading slash.
        path == "/api/view/folder" && request.url.queryParameter("path") == "data/upload/$viewer/ab/cd" -> json(photos(0, 1, 2))
        path == "/api/view/folder" -> json(photos(3))
        last == "thumbnail" -> MockResponse.Builder().addHeader("Content-Type", "image/jpeg")
          .body(Buffer().write(jpeg(colors[UUID.fromString(request.url.pathSegments[2]).leastSignificantBits.toInt() % colors.size]))).build()
        path == "/api/sync/ack" -> MockResponse(code = 204)
        else -> json("""{"res":"pong","id":"$viewer","major":5,"minor":12,"patch":0}""")
      }
    }
  }

  @Before
  fun signIn() {
    assumeTrue("somebody is signed in", core.sessions.state.value is SessionState.SignedOut)
    // Past the first run's questions, which are not this test's.
    core.appSettings.change { it.copy(folderOrder = FolderOrder.Ascending, introduced = true) }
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
    core.appSettings.change { it.copy(folderOrder = FolderOrder.Ascending) }
    runCatching { web.close() }
  }

  private fun open() {
    val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
  /** The timeline's grid, as a screen reader finds it, with photos in it. */
  private fun grid() = eventually("the grid") {
    nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull { it.className == "android.widget.GridView" && it.isVisibleToUser }
  }

  private fun text(of: String) = nodes(tag(of)).mapNotNull { it.text?.toString() }.joinToString(" ")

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

  private fun seen(name: String) = File(context.cacheDir, "folders-seen").apply { mkdirs() }.resolve("$name.png").outputStream()
    .use { out -> instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, out) }

  /** Down from Library to the folder of the first three photos. */
  private fun down() {
    open()
    tap("tab:Library")
    tap("library:folders")
    for (name in listOf("data", "upload", viewer, "ab")) tap("folder:$name")
    tap("folder:ef")
    grid()
    instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
    tap("folder:cd")
    grid()
  }

  @Test
  fun library_leads_down_to_a_folders_photos_and_its_crumbs_lead_back() {
    down()
    eventually("the folder's photos are counted") { if ("3 photos" in text("counts")) true else null }
    seen("photos")
    assertTrue(
      "asked as the Flutter app asks",
      requests.any { it.url.encodedPath == "/api/view/folder" && it.url.queryParameter("path") == "data/upload/$viewer/ab/cd" },
    )
    tap("crumb:data/upload")
    tag("folder:$viewer")
    seen("crumbed")
    instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
    tag("folder:upload")
  }

  @Test
  fun the_order_is_kept_when_the_window_is_made_anew() {
    down()
    tap("order")
    eventually("kept") { if (core.appSettings.state.value.folderOrder == FolderOrder.Descending) true else null }
    instrumentation.runOnMainSync { activity!!.recreate() }
    grid()
    eventually("still here, in the same order") { find("order")?.contentDescription?.toString()?.takeIf { "Z to A" in it } }
  }

  @Test
  fun without_the_server_what_was_loaded_is_shown_and_said_to_be_so() {
    down()
    eventually("3 photos") { if ("3 photos" in text("counts")) true else null }
    web.close()
    runBlocking { core.connection.check() }
    instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
    tap("folder:cd")
    tag("stale")
    grid()
    seen("offline")
    assertEquals("as last loaded", true, text("stale").startsWith("Offline"))
  }

  private companion object {
    const val TOKEN = "the-token-of-the-session"
    const val PHOTOS = 4
    val colors = listOf(Color.rgb(200, 40, 40), Color.rgb(40, 160, 60), Color.rgb(40, 80, 200), Color.rgb(220, 180, 40))
  }
}
