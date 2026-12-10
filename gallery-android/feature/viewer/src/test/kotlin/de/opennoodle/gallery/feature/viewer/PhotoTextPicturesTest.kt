package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The text over a photo: dimmed but for its boxes, one of them turned, and the chosen one's words over it. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PhotoTextPicturesTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @OptIn(ExperimentalRoborazziApi::class)
  @Test
  fun `a box chosen`() {
    lateinit var scene: Scene
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        Box(Modifier.fillMaxSize().testTag("window")) {
          val made = remember { Scene(scope).also { scene = it } }
          ViewerOverlay(made.stage, { })
        }
      }
    }
    compose.runOnIdle {
      scene.texts.of(1).value = listOf(
        PhotoText("Pizza Margherita", .3f, .4f, .7f, .4f, .7f, .6f, .3f, .6f),
        PhotoText("OPEN", .1f, .1f, .3f, .2f, .27f, .26f, .07f, .16f),
        PhotoText("12.50", .72f, .75f, .9f, .75f, .9f, .82f, .72f, .82f),
      )
      scene.timelines.show(photo(1))
      scene.stage.open(TimelineScope.Main(), row(1))
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-text-button").performClick()
    compose.onNodeWithTag("viewer-pages").performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
    val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = .003f))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/text-chosen.png", options)
  }
}
