package de.opennoodle.gallery.ui.map

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.SplittableRandom
import java.util.concurrent.CopyOnWriteArrayList

/** The engine itself: what it draws, where a finger finds a marker, and how fast it is with many (in the log under `GalleryMap`). */
@RunWith(AndroidJUnit4::class)
class MapOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context get() = instrumentation.targetContext
  private val folder get() = context.cacheDir.resolve("map-test")
  private val engine by lazy { MapLibreEngine(context, folder, "Gallery/test") }
  private val server = MockWebServer()
  private val state = MapState(MapPosition(GeoPoint(50.0, 10.0), 5.0))
  private var look by mutableStateOf(MapLook(null, false, Color.rgb(0, 0, 200)))
  private var content by mutableStateOf(MapContent())
  private var room by mutableStateOf(PaddingValues())
  private var isActive by mutableStateOf(true)
  private val tapped = CopyOnWriteArrayList<String>()
  private val places = CopyOnWriteArrayList<GeoPoint>()
  private lateinit var scenario: ActivityScenario<ComponentActivity>

  @Before fun begin() {
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
        "/style.json" -> MockResponse.Builder().addHeader("Content-Type", "application/json").body(
          """{"version":8,"sources":{"s":{"type":"vector","url":"${server.url("/tiles.json")}"}},"layers":[""" +
            """{"id":"g","type":"background","paint":{"background-color":"#00c800"}},{"id":"c","source":"s","source-layer":"x","type":"circle"}]}""",
        ).build()
        "/tiles.json" -> MockResponse.Builder().addHeader("Content-Type", "application/json").body(
          """{"tilejson":"2.0.0","tiles":["${server.url("/")}t/{z}/{x}/{y}.pbf"],"minzoom":0,"maxzoom":14,"attribution":"<a href=\"https://example.org/\">Example</a>"}""",
        ).build()
        "/land.json" -> MockResponse.Builder().addHeader("Content-Type", "application/json").body(
          """{"version":8,"sources":{"l":{"type":"geojson","data":{"type":"Polygon","coordinates":[[[0,0],[20,0],[20,20],[0,20],[0,0]]]}}},"layers":[""" +
            """{"id":"g","type":"background","paint":{"background-color":"#00ff00"}},{"id":"f","source":"l","type":"fill","paint":{"fill-color":"#ff0000","fill-antialias":false}}]}""",
        ).build()
        "/dark.json" -> MockResponse.Builder().addHeader("Content-Type", "application/json")
          .body("""{"version":8,"sources":{},"layers":[{"id":"g","type":"background","paint":{"background-color":"#ffff00"}}]}""").build()
        else -> MockResponse.Builder().code(404).build()
      }
    }
    server.start()
    scenario = ActivityScenario.launch(ComponentActivity::class.java)
  }

  @After fun end() {
    scenario.close()
    server.close()
  }

  private fun show() {
    scenario.onActivity { activity ->
      activity.setContent {
        engine.Map(
          state, look, content,
          object : MapListener {
            override fun onMarker(id: String) {
              tapped += id
            }

            override fun onTap(at: GeoPoint) {
              places += at
            }
          },
          Modifier.fillMaxSize(), room, isActive,
        )
      }
    }
    wait("a map") { state.visible != null && state.ground != Ground.Loading }
  }

  private fun wait(what: String, until: () -> Boolean) {
    val end = SystemClock.uptimeMillis() + 20_000
    while (SystemClock.uptimeMillis() < end) {
      if (until()) return
      Thread.sleep(50)
    }
    throw AssertionError("never $what")
  }

  private fun set(block: () -> Unit) {
    instrumentation.runOnMainSync(block)
    instrumentation.waitForIdleSync()
  }

  private fun color(): Int = instrumentation.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false).let { it.getPixel(it.width / 2, it.height / 2) }

  private fun isNear(one: Int, other: Int) = maxOf(kotlin.math.abs(Color.red(one) - Color.red(other)), kotlin.math.abs(Color.green(one) - Color.green(other)), kotlin.math.abs(Color.blue(one) - Color.blue(other))) < 24

  private fun tap(x: Float, y: Float) {
    val down = SystemClock.uptimeMillis()
    for ((action, at) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 60)) {
      instrumentation.uiAutomation.injectInputEvent(MotionEvent.obtain(down, at, action, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }, true)
    }
  }

  private fun center(): Pair<Float, Float> {
    var at = 0f to 0f
    scenario.onActivity { it.window.decorView.let { view -> at = view.width / 2f to view.height / 2f } }
    return at
  }

  private fun marker(id: String, at: GeoPoint, color: Int = Color.RED) = MapMarker(id, at, Bitmap.createBitmap(150, 150, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })

  @Test
  fun withoutAStyleThereIsAPlainGroundWithTheMarkers() {
    show()
    assertEquals(Ground.Missing, state.ground)
    wait("the ground") { isNear(color(), Color.rgb(0, 0, 200)) }
    set { content = MapContent(listOf(marker("1 1 -", GeoPoint(50.0, 10.0)))) }
    wait("the marker") { isNear(color(), Color.RED) }
    set { content = MapContent(listOf(marker("1 1 +", GeoPoint(50.0, 10.0), Color.YELLOW))) }
    wait("its new picture") { isNear(color(), Color.YELLOW) }
    set { content = MapContent() }
    wait("it gone") { isNear(color(), Color.rgb(0, 0, 200)) }
  }

  @Test
  fun theServersStyleIsDrawnWithItsCreditsAndTheMarkersStayWhenItChanges() {
    look = MapLook("${server.url("/style.json")}", false, Color.rgb(0, 0, 200))
    show()
    assertEquals(Ground.Shown, state.ground)
    wait("the style") { isNear(color(), Color.rgb(0, 200, 0)) }
    wait("its credits") { state.credits == listOf(Credit("Example", "https://example.org/")) }
    assertEquals("Gallery/test", server.takeRequest().headers["User-Agent"])
    set { content = MapContent(listOf(marker("1 1 +", GeoPoint(50.0, 10.0)))) }
    wait("the marker") { isNear(color(), Color.RED) }
    set { look = look.copy(style = null) }
    wait("no style") { state.ground == Ground.Missing }
    wait("the marker, still") { isNear(color(), Color.RED) }
    assertTrue(state.credits.isEmpty())
    set { look = look.copy(style = "${server.url("/nowhere.json")}") }
    wait("a style that is not there") { state.ground == Ground.Missing }
    wait("the marker, still") { isNear(color(), Color.RED) }
  }

  @Test
  fun aFingerFindsTheMarkerAndBesideItThePlace() {
    content = MapContent(listOf(marker("7 1 +", GeoPoint(50.0, 10.0))))
    show()
    wait("the marker") { isNear(color(), Color.RED) }
    val (x, y) = center()
    tap(x, y)
    wait("a marker") { tapped.toList() == listOf("7 1 +") }
    Thread.sleep(600)
    tap(x, y / 2)
    wait("a place") { places.isNotEmpty() }
    assertTrue("${places[0]}", places[0].latitude > 50.5 && kotlin.math.abs(places[0].longitude - 10) < .5)
  }

  @Test
  fun theMapGoesWhereItIsSentAndSaysWhereItIs() {
    show()
    set { state.moveTo(MapPosition(GeoPoint(-18.0, 178.0), 6.0)) }
    wait("Fiji") { state.position?.at?.let { kotlin.math.abs(it.latitude + 18) < .01 && kotlin.math.abs(it.longitude - 178) < .01 } == true }
    val around = state.visible!!
    assertTrue("$around", GeoPoint(-18.0, 178.0) in around && GeoPoint(52.0, 13.0) !in around)
    set { state.fit(GeoBounds(52.3, 13.0, 52.6, 13.6)) }
    wait("Berlin") { state.visible?.let { GeoPoint(52.3, 13.0) in it && GeoPoint(52.6, 13.6) in it && GeoPoint(50.0, 13.0) !in it } == true }
    set { state.fit(GeoBounds(1.0, 2.0, 1.0, 2.0)) }
    wait("one place") { state.position?.at?.let { kotlin.math.abs(it.latitude - 1) < .01 } == true }
    val zoom = state.position!!.zoom
    set { state.zoomBy(-2.0) }
    wait("out") { state.position!!.zoom < zoom - 1.9 }
    set { state.moveTo(MapPosition(GeoPoint(0.0, 0.0), 0.0)) }
    // As far as the map fills the window.
    wait("the world") { state.position!!.zoom < 1.2 }
    assertTrue("${state.visible}", GeoPoint(80.0, 0.0) in state.visible!! && GeoPoint(-80.0, 0.0) in state.visible!!)
  }

  @Test
  fun whatLiesOverTheMapIsNotInSight() {
    show()
    val before = state.visible!!
    set { room = PaddingValues(bottom = 300.dp) }
    wait("less in sight") { state.visible != before }
    assertTrue("$before ${state.visible}", state.visible!!.south > before.south)
  }

  @Test
  fun underAnotherPageItSaysNothingAndThenWhereItIs() {
    show()
    set { isActive = false }
    val before = state.position
    set { state.moveTo(MapPosition(GeoPoint(10.0, 20.0), 6.0)) }
    Thread.sleep(2_000)
    assertEquals(before, state.position)
    set { isActive = true }
    wait("where it is") { state.position?.at?.let { kotlin.math.abs(it.latitude - 10) < .01 } == true }
  }

  @Test
  fun itComesBackAfterTheAppWasLeftAndTheWindowMadeAnew() {
    content = MapContent(listOf(marker("7 1 +", GeoPoint(50.0, 10.0))))
    show()
    wait("the marker") { isNear(color(), Color.RED) }
    scenario.moveToState(Lifecycle.State.CREATED)
    scenario.moveToState(Lifecycle.State.RESUMED)
    wait("the marker, again") { isNear(color(), Color.RED) }
    scenario.recreate()
    show()
    wait("the marker, in a new window") { isNear(color(), Color.RED) }
  }

  @Test
  fun aPictureOfTheMapAndNoneWhereThereIsNoStyle() = runBlocking {
    val look = MapLook("${server.url("/style.json")}", false, Color.BLUE)
    val picture = engine.picture(look, MapPosition(GeoPoint(52.0, 13.0), 8.0), 200, 100, 2f)
    assertNotNull(picture)
    assertEquals(400 to 200, picture!!.width to picture.height)
    assertNull(engine.picture(look.copy(style = null), MapPosition(GeoPoint(52.0, 13.0), 8.0), 200, 100, 2f))
    assertNull(engine.picture(look.copy(style = "${server.url("/nowhere.json")}"), MapPosition(GeoPoint(52.0, 13.0), 8.0), 200, 100, 2f))
    engine.clear()
    assertTrue(folder.exists())
  }

  /** Each drawer has a thread of its own, and the main thread waits for it when it is taken down (#1532). */
  @Test
  fun smallMapsAreDrawnByOneAfterTheOtherEachWithItsPlaceSizeAndStyle() = runBlocking {
    val look = MapLook("${server.url("/land.json")}", false, Color.BLUE)
    val land = GeoPoint(10.0, 10.0)
    val sea = GeoPoint(40.0, 40.0)
    fun middle(picture: ImageBitmap?) = picture!!.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false).let { it.getPixel(it.width / 2, it.height / 4) }
    suspend fun draw(look: MapLook, at: GeoPoint, width: Int = 200) = engine.picture(look, MapPosition(at, 8.0), width, 100, 2f)
    val three = listOf(land, sea, land).map { async(Dispatchers.Default) { draw(look, it) } }.awaitAll()
    assertEquals(listOf(Color.RED, Color.GREEN, Color.RED), three.map(::middle))
    val wide = draw(look, sea, width = 300)
    assertEquals(600 to 200, wide!!.width to wide.height)
    assertEquals(Color.GREEN, middle(wide))
    // One left half way, and another look at once.
    val left = launch(Dispatchers.Main) { draw(look, land) }
    withContext(Dispatchers.Main) { left.cancel() }
    assertEquals(Color.YELLOW, middle(draw(look.copy(style = "${server.url("/dark.json")}"), land)))
    val threads = File("/proc/self/task").listFiles().orEmpty().map { runCatching { it.resolve("comm").readText().trim() }.getOrDefault("") }
    assertEquals(1, threads.count { it == "Snapshotter" })
  }

  private fun library(size: Int): MapMarkers {
    val random = SplittableRandom(1)
    return MapMarkers(
      size, LongArray(size) { it + 1L }, DoubleArray(size) { if (it % 10 == 0) random.nextDouble(-60.0, 70.0) else random.nextInt(20) * 2.0 + 20 + random.nextDouble(.1) },
      DoubleArray(size) { if (it % 10 == 0) random.nextDouble(-180.0, 180.0) else random.nextInt(20) * 3.0 - 20 + random.nextDouble(.1) }, BooleanArray(size) { true },
    )
  }

  /** Clusters of every zoom, and the main thread while the map flies and its markers change with it. */
  @Test
  fun manyPhotos() {
    show()
    val pictures = MarkerPictures(context.resources.displayMetrics.density, Locale.ENGLISH, MarkerPictures.Colors(-1, Color.BLUE, -1))
    for (size in listOf(10_000, 200_000)) {
      val markers = library(size)
      val t0 = SystemClock.elapsedRealtimeNanos()
      val index = MarkerIndex(markers)
      val places = SystemClock.elapsedRealtimeNanos()
      val levels = listOf(1.0, 4.0, 7.0, 10.0, 13.0).map { zoom ->
        val from = SystemClock.elapsedRealtimeNanos()
        index.clusters(GeoBounds(30.0, 0.0, 60.0, 30.0), zoom)
        (SystemClock.elapsedRealtimeNanos() - from) / 1e6
      }
      val gaps = ArrayList<Long>()
      val meter = object : Choreographer.FrameCallback {
        var before = 0L
        var isOn = true
        override fun doFrame(now: Long) {
          if (before != 0L) gaps += now - before
          before = now
          if (isOn) Choreographer.getInstance().postFrameCallback(this)
        }
      }
      set { Choreographer.getInstance().postFrameCallback(meter) }
      var shown = 0
      for (step in 0 until 8) {
        set { state.moveTo(MapPosition(GeoPoint(30.0 + step * 3, 10.0 - step), 3.0 + step % 4)) }
        Thread.sleep(1_000)
        val bounds = state.visible!!
        val made = index.clusters(bounds, state.position!!.zoom).take(200).map { MapMarker("${it.newest} ${it.count}", it.at, pictures.draw(null, Color.GRAY, it.count)) }
        shown = maxOf(shown, made.size)
        set { content = MapContent(made) }
        Thread.sleep(300)
      }
      set { meter.isOn = false }
      val sorted = gaps.sorted()
      Log.i(
        "GalleryMap",
        "%d photos: places %.0f ms, zooms %s ms, %d markers, frames %d, median %.1f ms, longest %.1f ms, over 33 ms %.2f%%".format(
          Locale.ROOT, size, (places - t0) / 1e6, levels.joinToString { "%.0f".format(Locale.ROOT, it) }, shown, sorted.size, sorted[sorted.size / 2] / 1e6, sorted.last() / 1e6,
          gaps.count { it > 33_000_000 } * 100.0 / gaps.size,
        ),
      )
    }
  }
}
