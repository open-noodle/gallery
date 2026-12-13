package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.opennoodle.gallery.core.api.CastPhase
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.api.CastState
import de.opennoodle.gallery.core.api.SlideshowLook
import de.opennoodle.gallery.core.api.SlideshowSettings
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerSettings
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The slideshow's controls and settings, and the screens to cast to: on a phone, right to left at twice the font, on a tablet lying. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class SlideshowPicturesTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene
  private val casting = FakeCasting()

  @OptIn(ExperimentalRoborazziApi::class)
  private fun capture(name: String, screen: Boolean = false) {
    compose.waitForIdle()
    val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = .003f))
    // A dialog is a window of its own.
    if (screen) captureScreenRoboImage("src/test/pictures/$name.png", options) else compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", options)
  }

  private fun slideshow(size: DpSize = Phone, rtl: Boolean = false, font: Float = 1f, look: SlideshowLook = SlideshowLook.Contain) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window(size, rtl) {
        DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(font)) {
          Box(Modifier.fillMaxSize().testTag("window")) {
            val made = remember { Scene(scope, casting).also { scene = it; it.settings.value = ViewerSettings(slideshow = SlideshowSettings(look = look)) } }
            SlideshowOverlay(made.stage, { })
          }
        }
      }
    }
    compose.mainClock.advanceTimeByFrame()
    compose.runOnIdle {
      scene.timelines.show(photo(1), photo(2))
      scene.stage.play(TimelineScope.Album(id("album")))
    }
    pass(500)
    compose.onNodeWithTag("slide-current", useUnmergedTree = true).performTouchInput { click(center) }
    pass(600)
  }

  private fun pass(ms: Long) {
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  @Test
  fun controls() {
    slideshow()
    capture("slideshow-controls")
  }

  @Test
  fun controlsRtlLargeFont() {
    casting.state.value = CastState(CastPhase.Connected, CastReceiver("tv", "Living room"))
    slideshow(rtl = true, font = 2f)
    capture("slideshow-controls-rtl-200")
  }

  @Test
  fun tabletBlurred() {
    slideshow(DpSize(1280.dp, 800.dp), look = SlideshowLook.Blurred)
    capture("slideshow-tablet-blurred")
  }

  @Test
  fun options() {
    compose.setContent {
      Window {
        DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2f)) {
          Surface(Modifier.fillMaxSize().testTag("window"), color = MaterialTheme.colorScheme.surface) {
            SlideshowOptions(SlideshowSettings(), { }, Modifier.verticalScroll(rememberScrollState()))
          }
        }
      }
    }
    capture("slideshow-options-200")
  }

  @Test
  fun castDialog() {
    casting.state.value = CastState(CastPhase.Connected, CastReceiver("tv", "Living room"))
    compose.setContent {
      Window { Box(Modifier.fillMaxSize().testTag("window")) { CastDialog(TwoScreens(casting), online = true) { } } }
    }
    capture("cast-dialog", screen = true)
  }

  @Test
  fun castDialogOffline() {
    compose.setContent {
      Window { Box(Modifier.fillMaxSize().testTag("window")) { CastDialog(casting, online = false) { } } }
    }
    capture("cast-dialog-offline", screen = true)
  }

  /** Two televisions, one of them connected. */
  private class TwoScreens(private val casting: FakeCasting) : de.opennoodle.gallery.core.api.Casting by casting {
    override suspend fun discover() = listOf(CastReceiver("tv", "Living room"), CastReceiver("kitchen", "Kitchen display"))
  }
}
