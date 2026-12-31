package de.opennoodle.gallery.bench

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
    assertEquals("the oldest photos are there", RealApp.OLDEST, app.year(app.firstPhoto()))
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
    repeat(3) { app.nextPhoto() }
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
    repeat(3) { app.fling(down = true) }
  }

  @Test
  fun searchName() = search {
    app.typeQuery(NAME)
    timed {
      app.tap("typing-fileName")
      app.awaitCount("search-count") { it in 1..NAMED }
    }
  }

  private fun search(act: () -> Unit) = journey(listOf(TraceSectionMetric(SECTION, TraceSectionMetric.Mode.Sum, targetPackageOnly = false))) {
    app.openSearch()
    act()
    app.closeSearch()
  }

  /** What the user waits for, from the touch to the answer. */
  private fun timed(act: () -> Unit) = app.atOnce {
    Trace.beginSection(SECTION)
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
    const val SECTION = "realbench:results"

    /** Every tenth photo is a favorite; 300 pictures share the names. */
    const val FAVORITES = 20_000
    const val NAME = "IMG_0123"
    const val NAMED = 667
  }
}
