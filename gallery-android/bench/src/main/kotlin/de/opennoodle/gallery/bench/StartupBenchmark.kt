package de.opennoodle.gallery.bench

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold start of the build that ships, on a device: `mise //gallery-android:startup`. The first photos are measured from
 * slice 13, when there are some.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
  @get:Rule val rule = MacrobenchmarkRule()

  /** What most people have right after an install or an update. */
  @Test
  fun coldWithProfile() = cold(CompilationMode.Partial(BaselineProfileMode.Require))

  /** The profile's worth: the same start without it. */
  @Test
  fun coldWithoutProfile() = cold(CompilationMode.None())

  private fun cold(compiled: CompilationMode) = rule.measureRepeated(
    packageName = APP,
    metrics = listOf(StartupTimingMetric()),
    compilationMode = compiled,
    startupMode = StartupMode.COLD,
    iterations = 10,
    setupBlock = { pressHome() },
  ) {
    startActivityAndWait()
  }

  private companion object {
    const val APP = "de.opennoodle.gallery.preview"
  }
}
