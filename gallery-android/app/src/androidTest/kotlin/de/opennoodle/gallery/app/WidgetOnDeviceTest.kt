package de.opennoodle.gallery.app

import android.app.job.JobScheduler
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.widget.MemoriesWidgetReceiver
import de.opennoodle.gallery.feature.widget.RandomWidgetReceiver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * Widgets of the app as it is, bound as a launcher binds them: added, filled from a server, resized, tapped, and empty after the
 * session. On an emulator where nobody is signed in.
 */
class WidgetOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as GalleryApp
  private val core by lazy { runBlocking { app.graph.core.await() } }
  private val viewer = UUID(7, 7).toString()
  private val web = MockWebServer()
  private val requests = CopyOnWriteArrayList<RecordedRequest>()

  @Volatile private var locked = emptySet<Int>()
  private val manager = AppWidgetManager.getInstance(context)
  private val host = AppWidgetHost(context, 35)
  private val ids = ArrayList<Int>()

  @Before
  fun nobody() {
    assumeTrue("somebody is signed in", core.sessions.state.value is SessionState.SignedOut)
    shell("appwidget grantbind --package ${context.packageName} --user 0")
    onMain { host.startListening() }
  }

  @After
  fun remove() {
    ids.forEach(host::deleteAppWidgetId)
    onMain { host.stopListening() }
    runBlocking { core.sessions.signOut() }
    runCatching { web.close() }
  }

  private fun shell(command: String) =
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

  private fun <T> onMain(block: () -> T): T {
    var out: Result<T>? = null
    instrumentation.runOnMainSync { out = runCatching(block) }
    return out!!.getOrThrow()
  }

  private fun id(i: Int) = UUID(1, i.toLong())

  private fun asset(i: Int): String {
    val at = "2024-01-${10 + i}T12:00:00.000Z"
    val checksum = Base64.getEncoder().encodeToString("checksum $i of twenty".toByteArray().copyOf(20))
    return """{"type":"AssetV2","data":{"id":"${id(i)}","ownerId":"$viewer","originalFileName":"IMG_$i.jpg","thumbhash":null,"checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"IMAGE","deletedAt":null,"isFavorite":false,"visibility":"${if (i in locked) "locked" else "timeline"}","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":1600,"height":1200,"isEdited":false,"createdAt":"$at"},"ack":"AssetV2|$i"}""" + "\n"
  }

  private fun jpeg(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
    createBitmap(1600, 1200).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
  }.toByteArray()

  private val server = object : Dispatcher() {
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    override fun dispatch(request: RecordedRequest): MockResponse {
      requests += request
      val path = request.url.encodedPath
      val segments = request.url.pathSegments
      return when {
        path == "/api/sync/stream" -> MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json")
          .body(colors.indices.joinToString("", transform = ::asset) + """{"type":"SyncCompleteV1","data":{},"ack":"SyncCompleteV1|1"}""" + "\n").build()
        path == "/api/memories" -> json("""[{"id":"${id(90)}","type":"on_this_day","data":{"year":2020},"assets":[{"id":"${id(MEMORY)}","visibility":"timeline"}]}]""")
        segments.last() == "thumbnail" -> MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body(Buffer().write(jpeg(colors[index(segments[2])]))).build()
        segments.getOrNull(1) == "assets" -> index(segments[2]).let { i ->
          if (i in locked) MockResponse.Builder().code(400).addHeader("Content-Type", "application/json").body("""{"message":"Not found or no asset.read access"}""").build()
          else json("""{"id":"${id(i)}","visibility":"timeline"}""")
        }
        path == "/api/sync/ack" -> MockResponse(code = 204)
        else -> json("""{"res":"pong","id":"$viewer","major":5,"minor":12,"patch":0}""")
      }
    }

    private fun index(id: String) = UUID.fromString(id).leastSignificantBits.toInt()
  }

  private fun signIn() = runBlocking {
    web.dispatcher = server
    web.start()
    core.sessions.signIn(AccountKey(RemoteId.parse(viewer)!!, "here"), SessionSecret("${web.url("/api")}", TOKEN, SignedInUser("", "")))
    assertTrue(core.sync.sync())
    val source = core.timelines.open(TimelineScope.Main())!!
    source.use { withTimeout(20_000) { it.state.first { state -> state is TimelineState.Ready && state.snapshot.size > 0 } } }
  }

  /** As a launcher adds one, [dp] by [dp]. */
  private fun bind(receiver: Class<*>, dp: Int = 160): AppWidgetHostView {
    val widget = host.allocateAppWidgetId().also { ids += it }
    val options = sized(dp)
    assertTrue(manager.bindAppWidgetIdIfAllowed(widget, ComponentName(context, receiver), options))
    return onMain { host.createView(context, widget, manager.getAppWidgetInfo(widget)).also { layout(it, dp) } }
  }

  private fun sized(dp: Int) = Bundle().apply {
    for (option in listOf(
      AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,
      AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,
    )) putInt(option, dp)
  }

  private fun pixels(dp: Int) = (dp * context.resources.displayMetrics.density).toInt()

  private fun layout(view: View, dp: Int) {
    if (view.layoutParams == null) view.layoutParams = FrameLayout.LayoutParams(pixels(dp), pixels(dp))
    view.measure(View.MeasureSpec.makeMeasureSpec(pixels(dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(pixels(dp), View.MeasureSpec.EXACTLY))
    view.layout(0, 0, pixels(dp), pixels(dp))
  }

  private fun View.all(): Sequence<View> = sequenceOf(this) + if (this is ViewGroup) (0 until childCount).asSequence().flatMap { getChildAt(it).all() } else emptySequence()

  private fun texts(view: View) = onMain { view.all().filterIsInstance<TextView>().map { "${it.text}" }.filter { it.isNotEmpty() }.toList() }
  /** Without the name the launcher gives the widget. */
  private fun described(view: View) = onMain { view.all().drop(1).mapNotNull { it.contentDescription?.toString() }.toList() }

  private fun drawn(view: View, dp: Int = 160, name: String? = null): Bitmap = onMain {
    layout(view, dp)
    createBitmap(view.width, view.height).also { view.draw(Canvas(it)) }
  }.also { bitmap ->
    name?.let { File(context.cacheDir, "widgets-seen").apply { mkdirs() }.resolve("$it.png").outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) } }
  }

  /** Of what is in the middle; null when it is no photo. */
  private fun photoIn(view: View, dp: Int = 160): Int? {
    val pixel = drawn(view, dp).let { it.getPixel(it.width / 2, it.height / 2) }
    return colors.indexOfFirst { color -> listOf(16, 8, 0).all { Math.abs((pixel shr it and 255) - (color shr it and 255)) < 12 } }.takeIf { it >= 0 }
  }

  private fun eventually(what: String, check: () -> Boolean) {
    val until = System.nanoTime() + 60_000_000_000
    while (!check()) {
      if (System.nanoTime() > until) throw AssertionError(what)
      Thread.sleep(100)
    }
  }

  @Test
  fun a_widget_of_somebody_who_is_signed_out_asks_them_to_sign_in_and_fills_once_they_have() {
    val random = bind(RandomWidgetReceiver::class.java)
    eventually("asks: ${texts(random)}") { texts(random) == listOf("Sign in to see your photos here") }
    drawn(random, name = "signed-out")
    signIn()
    eventually("a photo") { photoIn(random) != null }
    assertEquals(listOf("Image taken on"), described(random).map { it.take(14) })
    drawn(random, name = "random")
    for (request in requests) assertFalse("${request.url}", TOKEN in "${request.url}")

    runBlocking { core.sessions.signOut() }
    eventually("asks again") { texts(random) == listOf("Sign in to see your photos here") && photoIn(random) == null }
    // Neither photo nor address is left, where a widget could have kept them.
    val files = context.dataDir.walkTopDown().filter { it.isFile && "/log" !in it.path && "cache" !in it.path }.toList()
    assertEquals(emptyList<File>(), files.filter { it.extension == "jpg" })
  }

  @Test
  fun a_memory_says_how_long_ago_it_was_and_opens_itself() {
    signIn()
    val memories = bind(MemoriesWidgetReceiver::class.java, 250)
    eventually("the memory") { photoIn(memories, 250) == MEMORY }
    val years = java.time.LocalDate.now().year - 2020
    assertEquals(listOf("$years years ago"), texts(memories))
    drawn(memories, 250, "memories")

    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    onMain { assertTrue(memories.all().first { it.hasOnClickListeners() }.performClick()) }
    val activity = instrumentation.waitForMonitorWithTimeout(monitor, 20_000)
    assertNotNull("opens the app", activity)
    assertEquals("noodle-gallery://memory?id=${id(90)}", activity.intent.dataString)
    onMain { activity.finish() }
  }

  @Test
  fun the_picture_is_as_large_as_the_widget_and_below_what_android_takes() {
    signIn()
    val random = bind(RandomWidgetReceiver::class.java, 110)
    eventually("a photo") { photoIn(random, 110) != null }
    fun bitmap() = onMain { (random.all().filterIsInstance<ImageView>().first().drawable as android.graphics.drawable.BitmapDrawable).bitmap }
    assertEquals(pixels(110).toDouble(), bitmap().height.toDouble(), 2.0)
    val before = photoIn(random, 110)
    onMain { random.updateAppWidgetOptions(sized(300)) }
    val screen = context.resources.displayMetrics
    eventually("larger: ${bitmap().height}") { Math.abs(bitmap().height - pixels(300)) <= 2 }
    assertEquals("the same photo", before, photoIn(random, 300))
    assertTrue(bitmap().allocationByteCount <= 3L * screen.widthPixels * screen.heightPixels * 1.2)
    drawn(random, 300, "resized")
    // The largest there can be, in a window of the whole screen.
    onMain { random.updateAppWidgetOptions(sized(5_000)) }
    eventually("the largest") { bitmap().height > pixels(300) }
    assertNotNull(photoIn(random, 300))
  }

  @Test
  fun a_photo_that_is_locked_goes_from_the_widget_at_once() {
    signIn()
    locked = colors.indices.toSet() - 0
    val random = bind(RandomWidgetReceiver::class.java)
    eventually("the one that is not locked") { photoIn(random) == 0 }
    locked = colors.indices.toSet()
    runBlocking { assertTrue(core.sync.resync()) }
    eventually("gone: ${texts(random)}") { photoIn(random) == null && texts(random) == listOf("No photos yet") }
  }

  @Test
  fun its_work_waits_for_no_internet_and_ends_with_it() {
    signIn()
    val random = bind(RandomWidgetReceiver::class.java)
    eventually("a photo") { photoIn(random) != null }
    val jobs = context.getSystemService(JobScheduler::class.java)
    // From Android 14 on WorkManager's are kept apart.
    fun all() = if (Build.VERSION.SDK_INT >= 34) jobs.pendingJobsInAllNamespaces.values.flatten() else jobs.allPendingJobs
    fun ours() = all().filter { it.id in 100_000..199_999 && it.extras.getString("EXTRA_WORK_SPEC_ID") != null && it.requiredNetwork == null && it.isRequireBatteryNotLow }
    eventually("scheduled: ${all()}") { ours().isNotEmpty() }
    assertTrue("among the numbers of WorkManager's own", all().filter { "androidx.work" in it.service.className }.all { it.id in 100_000..199_999 })
    val widget = ids.removeAt(0)
    host.deleteAppWidgetId(widget)
    eventually("cancelled") { ours().isEmpty() }
    eventually("forgotten") { File(context.noBackupFilesDir, "widgets/widgets.json").readText() == """{"widgets":{}}""" || !File(context.noBackupFilesDir, "widgets").list()!!.any { it.endsWith(".jpg") } }
  }

  @Test
  fun it_is_set_up_in_the_app_s_own_screen() {
    signIn()
    val random = bind(RandomWidgetReceiver::class.java)
    val widget = ids.single()
    val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(manager.getAppWidgetInfo(widget).configure)
      .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val activity = instrumentation.startActivitySync(intent) as androidx.activity.ComponentActivity
    eventually("open") { activity.lifecycle.currentState == Lifecycle.State.RESUMED }
    Thread.sleep(3_000)
    File(context.cacheDir, "widgets-seen").apply { mkdirs() }.resolve("configure.png").outputStream()
      .use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    onMain { activity.finish() }
    // For a widget that is nobody's, or not ours, there is nothing.
    val none = instrumentation.startActivitySync(Intent(intent).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 999_999))
    eventually("ends") { none.isFinishing || none.isDestroyed }
    assertNotNull(random)
  }

  /** The app as it is shipped, installed beside this one: `-e widgetsOf de.opennoodle.gallery.preview`, where nobody is signed in. */
  @Test
  fun another_app_s_widgets_are_drawn_too() {
    val app = InstrumentationRegistry.getArguments().getString("widgetsOf")
    assumeTrue("no app named", app != null)
    for (kind in listOf("Random", "Memories")) {
      val widget = host.allocateAppWidgetId().also { ids += it }
      assertTrue(manager.bindAppWidgetIdIfAllowed(widget, ComponentName(app!!, "de.opennoodle.gallery.feature.widget.${kind}WidgetReceiver"), sized(160)))
      val view = onMain { host.createView(context, widget, manager.getAppWidgetInfo(widget)).also { layout(it, 160) } }
      eventually("$kind: ${texts(view)}") { texts(view) == listOf("Sign in to see your photos here") }
    }
  }

  private companion object {
    const val TOKEN = "the-token-of-the-session"
    const val MEMORY = 2
    val colors = listOf(Color.rgb(200, 40, 40), Color.rgb(40, 160, 60), Color.rgb(40, 80, 200), Color.rgb(220, 180, 40))
  }
}
