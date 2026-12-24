package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A motion photo plays once and is the photo again, as on iOS (`ViewerController.stopMotion`) and in Flutter (`_onPlaybackEnded`). */
@RunWith(AndroidJUnit4::class)
class MotionPhotoTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene

  private fun show(photo: de.opennoodle.gallery.core.api.AssetDetails = photo(1, motion = true)) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember { Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.clips.on = true
      scene.timelines.show(photo)
      scene.stage.open(TimelineScope.Main(), photo.ref.row)
    }
    compose.waitForIdle()
  }

  private fun end() {
    compose.runOnIdle { scene.clips.clip!!.listener!!.onEnd() }
    compose.waitForIdle()
  }

  private fun press() = compose.onNodeWithTag("viewer-motion").performClick().also { compose.waitForIdle() }

  private fun finger(what: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) {
    compose.onNodeWithTag("viewer-pages").performTouchInput(what)
    compose.waitForIdle()
  }

  private fun hold() = finger {
    down(center)
    advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
    move()
  }

  private fun assertPlays(why: String) {
    compose.onAllNodesWithTag("viewer-clip").assertCountEquals(1)
    compose.onNodeWithTag("viewer-motion").assertContentDescriptionEquals("Stop Motion Photo")
    assertEquals(why, true, scene.clips.clip?.isPlaying)
  }

  private fun assertIsThePhoto() {
    compose.onAllNodesWithTag("viewer-clip").assertCountEquals(0)
    compose.onNodeWithTag("viewer-motion").assertContentDescriptionEquals("Play Motion Photo")
  }

  @Test
  fun `played with its button it is the photo again at its end, each time`() {
    show()
    assertIsThePhoto()
    repeat(2) {
      press()
      assertPlays("time $it")
      end()
      assertIsThePhoto()
    }
    assertEquals("from its start each time", 2, scene.clips.asked.count { it == "open" })
  }

  @Test
  fun `its button stops it before its end`() {
    show()
    press()
    press()
    assertIsThePhoto()
  }

  @Test
  fun `held to its end it is the photo again, and stays so when it is let go`() {
    show()
    hold()
    assertPlays("held")
    end()
    assertIsThePhoto()
    finger { up() }
    assertIsThePhoto()
  }

  @Test
  fun `let go before its end it is the photo again, each time`() {
    show()
    repeat(2) {
      hold()
      assertPlays("time $it")
      finger { up() }
      assertIsThePhoto()
    }
  }

  @Test
  fun `a tap leaves one that its button plays`() {
    show()
    press()
    finger { click() }
    assertEquals(true, scene.clips.clip?.isPlaying)
    compose.onAllNodesWithTag("viewer-clip").assertCountEquals(1)
  }

  @Test
  fun `a video that ends stays on its last picture`() {
    show(photo(1, kind = AssetKind.Video))
    end()
    compose.onAllNodesWithTag("viewer-clip").assertCountEquals(1)
  }
}
