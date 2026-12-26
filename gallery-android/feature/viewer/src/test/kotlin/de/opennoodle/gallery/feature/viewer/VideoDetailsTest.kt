package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A video stops on its frame above its details, and plays on once they are gone, whichever way they went. */
@RunWith(AndroidJUnit4::class)
class VideoDetailsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val clips = FakeClips()
  private lateinit var scene: Scene

  private fun show(vararg photos: AssetDetails, size: DpSize = Phone) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window(size) {
        val made = remember { Scene(scope, given = clips).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), photos.first().ref.row)
    }
    compose.waitForIdle()
  }

  private fun showVideo(vararg others: AssetDetails, size: DpSize = Phone) {
    show(photo(1, kind = AssetKind.Video), *others, size = size)
    frame()
    assertEquals("seen from its first frame", 1f, opacity())
  }

  /** The video's own opacity over its poster: its view's, and not a layer's, which leaves a SurfaceView's hole as it is. */
  private fun opacity(): Float = compose.runOnIdle { clips.made.last().into!!.alpha }

  private fun place() = compose.onNodeWithTag("viewer-clip").fetchSemanticsNode().boundsInRoot

  private fun frame() {
    compose.runOnIdle { clips.made.last().listener!!.onFrame() }
    compose.waitForIdle()
  }

  private fun openDetails() {
    val pages = compose.onNodeWithTag("viewer-pages")
    pages.performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    pages.performTouchInput {
      down(center)
      repeat(10) { moveBy(Offset(0f, -height / 20f)) }
      up()
    }
    compose.waitForIdle()
    compose.onAllNodesWithTag("viewer-details").onFirst().assertExists()
    assertEquals("they hold it", false, clips.made.last().playing)
  }

  /** [from]: how far below their top the finger goes down. */
  private fun swipeDetailsAway(from: Float) {
    compose.onAllNodesWithTag("viewer-details").onFirst().performTouchInput {
      down(Offset(centerX, from))
      repeat(10) { moveBy(Offset(0f, 20f)) }
      up()
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
  }

  private fun seenAndPlaying() {
    assertTrue("it plays on", clips.made.last().playing)
    assertEquals("and is seen", 1f, opacity())
  }

  @Test
  fun `the frame it stopped on stays above its details, as wide as the screen`() {
    showVideo()
    val whole = place()
    openDetails()
    assertEquals("not its poster, which is its first frame", 1f, opacity())
    val window = compose.onNodeWithTag("viewer").fetchSemanticsNode().boundsInRoot
    val above = place()
    assertEquals(whole.size, above.size)
    assertEquals(whole.left, above.left)
    // The details begin a third of the way down, over the picture's lowest 24 dp.
    assertEquals(window.height * (1 / 3f + 24 / 915f), above.bottom, 1.5f)
    swipeDetailsAway(from = 100f)
    assertEquals(whole, place())
  }

  @Test
  fun `too high for the room above its details, it keeps its size, and its upper part leaves the window`() {
    // The picture is 4:3, and so 60% as high as this window.
    showVideo(size = DpSize(400.dp, 500.dp))
    val whole = place()
    openDetails()
    val above = compose.onNodeWithTag("viewer-clip").fetchSemanticsNode()
    assertEquals(whole.height, above.size.height.toFloat(), 1f)
    assertTrue("${above.positionInRoot}", above.positionInRoot.y < 0f)
    swipeDetailsAway(from = 100f)
    assertEquals(whole, place())
  }

  @Test
  fun `closed by back, the video is seen again`() {
    showVideo()
    openDetails()
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
    seenAndPlaying()
  }

  @Test
  fun `pulled down by their list, the video is seen again`() {
    showVideo()
    openDetails()
    swipeDetailsAway(from = 100f)
    seenAndPlaying()
  }

  @Test
  fun `pulled down by their handle, the video is seen again`() {
    showVideo()
    openDetails()
    swipeDetailsAway(from = 5f)
    seenAndPlaying()
  }

  @Test
  fun `the video is seen when the viewer comes back to it from the next photo`() {
    showVideo(photo(2))
    openDetails()
    swipeDetailsAway(from = 100f)
    val pages = compose.onNodeWithTag("viewer-pages")
    pages.performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertEquals(row(2), scene.stage.opened?.row)
    pages.performTouchInput { swipeRight() }
    compose.waitForIdle()
    assertEquals(row(1), scene.stage.opened?.row)
    assertEquals("a player and a view of its own", 2, clips.made.size)
    frame()
    seenAndPlaying()
  }

  @Test
  fun `the app left and opened again, it waits for its details, and plays on once they are closed`() {
    showVideo()
    openDetails()
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertExists()
    assertEquals("they still hold it", false, clips.made.last().playing)
    swipeDetailsAway(from = 100f)
    seenAndPlaying()
  }

  @Test
  fun `the motion of a motion photo stays above its details as well`() {
    show(photo(1, motion = true))
    val page = compose.onNodeWithTag("viewer-page")
    page.performTouchInput { down(center) }
    compose.mainClock.advanceTimeBy(1_000)
    frame()
    page.performTouchInput { repeat(10) { moveBy(Offset(0f, -height / 20f)) } }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertExists()
    assertEquals("they hold it", false, clips.made.last().playing)
    assertEquals(1f, opacity())
  }

  @Test
  fun `dragged down to close the viewer, it gives way to its poster`() {
    showVideo()
    compose.onNodeWithTag("viewer-pages").performTouchInput {
      down(center)
      repeat(4) { moveBy(Offset(0f, 20f)) }
    }
    compose.waitForIdle()
    assertEquals(0f, opacity())
  }
}
