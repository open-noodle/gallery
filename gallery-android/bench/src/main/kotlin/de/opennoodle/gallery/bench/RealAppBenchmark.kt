package de.opennoodle.gallery.bench

import android.os.SystemClock
import android.os.Trace
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMacrobenchmarkApi
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.util.regex.Pattern
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app that ships over 200,000 photos on a real server: `tools/realbench/run.py`, which starts the server and installs the build.
 * [firstSync] signs in; the others go on from there, and each says what it reached.
 */
@OptIn(ExperimentalMetricApi::class, ExperimentalMacrobenchmarkApi::class)
@RunWith(AndroidJUnit4::class)
class RealAppBenchmark {
  @get:Rule val rule = MacrobenchmarkRule()

  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val arguments = InstrumentationRegistry.getArguments()
  private val port = arguments.getString("realbench")?.toInt() ?: 0
  private val app = RealApp(device, port)

  /** Fewer, to try the driver out: `-e iterations 1`. */
  private fun iterations(usual: Int) = arguments.getString("iterations")?.toInt() ?: usual

  @Before
  fun asked() = assumeTrue("not asked for", port != 0)

  @Test
  fun firstSync() {
    val sent = app.signIn()
    val (synced, peak) = app.awaitSynced()
    app.toTop()
    app.scrub(to = 1f, ms = 1_500, andBack = false)
    device.waitForIdle()
    assertEquals("the oldest photos are there", RealApp.OLDEST, app.yearOnceIn(RealApp.OLDEST))
    File(arguments.getString("additionalTestOutputDir")!!, "first-sync.json")
      .writeText(JSONObject(mapOf("syncMs" to synced - sent, "peakPssMb" to peak)).toString())
  }

  @Test
  fun coldStart() = rule.measureRepeated(
    packageName = RealApp.APP,
    metrics = listOf(StartupTimingMetric()),
    compilationMode = COMPILED,
    startupMode = StartupMode.COLD,
    iterations = iterations(10),
    setupBlock = { pressHome() },
  ) {
    startActivityAndWait()
    app.tag("page:Photos")
    app.firstPhoto()
  }

  @Test
  fun timelineFling() = journey {
    val before = app.firstPhoto()
    repeat(6) { app.fling(down = true) }
    assertNotEquals("the photos moved", before, app.firstPhoto())
    repeat(2) { app.fling(down = false) }
  }

  @Test
  fun timelineScrub() = journey {
    app.scrub(to = .5f, ms = 2_500, andBack = true) {
      val year = app.year(app.firstPhoto())
      assertTrue("halfway in $year", year < RealApp.NEWEST - 5)
    }
  }

  @Test
  fun photoAndDetails() = journey {
    app.openPhoto()
    app.openDetails()
    app.scrollDetails("details-tags")
    app.closeDetails()
    val first = app.says("viewer")
    repeat(3) { app.nextPhoto() }
    assertNotEquals("another photo", first, app.says("viewer"))
    app.closeViewer()
  }

  @Test
  fun searchFilter() = search {
    app.tap("search-filters")
    app.tag("widget-favorites")
    timed {
      app.tap("widget-favorites")
      app.awaitCount("filters-show") { it == FAVORITES }
    }
    app.tap("filters-show")
    app.awaitCount("search-count") { it == FAVORITES }
    app.flingPhotos(3)
  }

  @Test
  fun searchName() = search {
    app.typeQuery(NAME)
    timed {
      app.tap("typing-fileName")
      app.awaitCount("search-count") { it in 1..NAMED }
    }
  }

  @Test
  fun map() = journey(times("map")) {
    app.openCollections()
    app.reach("places-map")
    timed("map") {
      app.tap("places-map")
      app.awaitCount("map-count") { it > 0 }
    }
    val whole = app.says("map-count")
    app.pinchMap(open = true)
    app.awaitChange("map-count", whole)
    repeat(3) { app.dragMap(left = it % 2 == 0) }
    app.pinchMap(open = false)
    app.awaitCount("map-count") { it > 0 }
    app.back()
  }

  @Test
  fun place() = journey(times("places", "place")) {
    app.openCollections()
    app.reach("map-card")
    timed("places") {
      app.tap("map-card")
      app.awaitOne(RealApp.PLACE)
    }
    repeat(2) { app.fling(down = true) }
    app.toListTop(RealApp.PLACE)
    // Home, with half of all photos.
    val one = app.find(RealApp.PLACE, "Berlin")
    timed("place") {
      app.tapAt(one)
      app.awaitPhotos(without = RealApp.PLACE)
    }
    app.flingPhotos(2)
    app.back(2)
  }

  @Test
  fun people() = journey(times("people", "person")) {
    app.openCollections()
    app.reach("people-all")
    timed("people") {
      app.tap("people-all")
      app.awaitOne(RealApp.PERSON)
    }
    repeat(3) { app.fling(down = true) }
    app.toListTop(RealApp.PERSON)
    val one = app.find(RealApp.PERSON, "Person 001")
    timed("person") {
      app.tapAt(one)
      app.awaitPhotos(without = RealApp.PERSON)
    }
    app.flingPhotos(2)
    app.back(2)
  }

  @Test
  fun album() = collection("albums", "album", "Albums", RealApp.ALBUM, "Album 01")

  @Test
  fun space() = collection("spaces", "space", "Spaces", RealApp.SPACE, "Space 01")

  /** A list of them, then the one with ten thousand photos or more. */
  private fun collection(all: String, one: String, tab: String, card: Pattern, name: String) = journey(times(all, one)) {
    timed(all) {
      app.tap("tab:$tab")
      app.awaitOne(card)
    }
    app.fling(down = true)
    app.fling(down = false)
    val big = app.find(card, name)
    timed(one) {
      app.tapAt(big)
      app.awaitPhotos(without = card)
    }
    app.flingPhotos(4)
    app.back()
  }

  @Test
  fun memories() = journey(times("memory")) {
    val card = app.memory()
    timed("memory") {
      app.tapAt(card)
      app.tag("memory-player")
    }
    // It goes on by itself, and then by hand.
    val shown = app.says("memory-player")
    SystemClock.sleep(8_000)
    repeat(3) { app.nextInMemory() }
    assertNotEquals("the memory went on", shown, app.says("memory-player"))
    app.back()
    app.gone("memory-player")
  }

  @Test
  fun libraryPages() = journey(times("favorites", "trash", "folders")) {
    for ((name, row) in listOf("favorites" to "quick:Favorites", "trash" to "library:Trash")) {
      app.openCollections()
      app.reach(row)
      timed(name) {
        app.tap(row)
        app.awaitPhotos(without = RealApp.COLLECTIONS)
      }
      app.flingPhotos(2)
      app.back()
    }
    app.openCollections()
    app.reach("library:folders")
    timed("folders") {
      app.tap("library:folders")
      app.awaitOne(RealApp.FOLDER)
    }
    // The server's own folders: one in another down to the photos.
    val deep = app.downToPhotos()
    repeat(2) { app.fling(down = true) }
    app.back(deep + 1)
  }

  private fun times(vararg names: String) = names.map { TraceSectionMetric("realbench:$it", TraceSectionMetric.Mode.Sum, targetPackageOnly = false) }

  private fun search(act: () -> Unit) = journey(times("results")) {
    app.openSearch()
    act()
    app.closeSearch()
  }

  /** What the user waits for, from the touch to the answer. */
  private fun timed(name: String = "results", act: () -> Unit) = app.atOnce {
    Trace.beginSection("realbench:$name")
    try {
      act()
    } finally {
      Trace.endSection()
    }
  }

  private fun journey(more: List<Metric> = emptyList(), act: () -> Unit) {
    var started = false
    rule.measureRepeated(
      packageName = RealApp.APP,
      metrics = listOf(FrameTimingMetric(), LateFrames(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)) + more,
      compilationMode = COMPILED,
      iterations = iterations(5),
      setupBlock = {
        // Each journey starts in a process of its own.
        if (!started) {
          killProcess()
          startActivityAndWait()
        }
        started = true
        app.toTop()
      },
    ) { act() }
  }

  private companion object {
    /** `run.py` compiled it by its profile and checked that. */
    val COMPILED = CompilationMode.Ignore()

    /** Every tenth photo is a favorite; 300 pictures share the names. */
    const val FAVORITES = 20_000
    const val NAME = "IMG_0123"
    const val NAMED = 667
  }
}
