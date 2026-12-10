package de.opennoodle.gallery.feature.backup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * Every state on the phone by day, whole. Each other setup takes every fifth state at half its size, a different fifth each, so
 * every state is also drawn once dark, right to left, at 200 %, lying or on a tablet: 178 pictures instead of 534.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest(private val setup: Setup) {
  @get:Rule val compose = createComposeRule()

  private val zone = TimeZone.getDefault()

  @Before
  fun utc() {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  @After
  fun back() = TimeZone.setDefault(zone)

  private var shown by mutableStateOf<Pair<String, @Composable () -> Unit>?>(null)

  @OptIn(ExperimentalRoborazziApi::class)
  private fun pictures(pages: Map<String, @Composable () -> Unit>) {
    compose.setContent { Window(setup) { shown?.let { (name, page) -> key(name) { page() } } } }
    val whole = setup == Setup.Phone
    // Letters come out a shade different on another machine, and the whole is the same.
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .004f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    val record = RoborazziOptions.RecordOptions(resizeScale = if (whole) 1.0 else .5)
    val others = Setup.entries.size - 1
    for ((name, page) in pages.entries.filterIndexed { i, _ -> whole || i % others == setup.ordinal - 1 }.map { it.key to it.value }) {
      shown = name to page
      compose.waitForIdle()
      val file = "src/test/pictures/${setup.name.lowercase()}/$name.png"
      compose.onNodeWithTag("window").captureRoboImage(file, RoborazziOptions(compareOptions = compare, recordOptions = record))
    }
  }

  @Test
  fun status() = pictures(Pages.status)

  @Test
  fun pages() = pictures(Pages.others)

  companion object {
    @JvmStatic
    @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
    fun setups() = Setup.entries.toList()
  }
}
