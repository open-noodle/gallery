package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A video zooms as a photo does (`asset_page.widget.dart`, where a video is in a PhotoView as well), and plays on. */
@RunWith(AndroidJUnit4::class)
class VideoZoomTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val clips = FakeClips()
  private lateinit var scene: Scene
  private val pages get() = compose.onNodeWithTag("viewer-pages")

  private fun show(vararg photos: AssetDetails) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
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

  private fun showVideo(vararg others: AssetDetails) {
    show(photo(1, kind = AssetKind.Video), *others)
    frame()
  }

  private fun frame() {
    compose.runOnIdle { clips.made.last().listener!!.onFrame() }
    compose.waitForIdle()
  }

  /** Where the video is, also what of it is beyond the screen. */
  private fun place(): Rect {
    val it = compose.onNodeWithTag("viewer-clip").fetchSemanticsNode().layoutInfo.coordinates
    val size = it.size.toSize()
    return Rect(it.localToRoot(Offset.Zero), it.localToRoot(Offset(size.width, size.height)))
  }

  private fun opacity(): Float {
    val layer = compose.onNodeWithTag("viewer-clip").fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier }
      .filterIsInstance<InspectableValue>().single { it.nameFallback == "graphicsLayer" }
    @Suppress("UNCHECKED_CAST")
    val block = layer.inspectableElements.single { it.name == "block" }.value as GraphicsLayerScope.() -> Unit
    return compose.runOnIdle { GraphicsLayerScope().apply(block).alpha }
  }

  private fun seenAndPlaying() {
    assertEquals("it is seen", 1f, opacity())
    assertTrue("and plays on", clips.made.last().playing)
  }

  private fun assertNear(expected: Rect, now: Rect) {
    assertEquals(expected.left, now.left, 1f)
    assertEquals(expected.top, now.top, 1f)
    assertEquals(expected.right, now.right, 1f)
    assertEquals(expected.bottom, now.bottom, 1f)
  }

  /**
   * Two fingers in the middle of the screen, from [from] to [to] pixels to either side of it. They rest before they are lifted: how a
   * pinch lets go is another matter (#1520).
   */
  private fun pinch(from: Float, to: Float, lift: Boolean = true) {
    pages.performTouchInput {
      down(0, center - Offset(from, 0f))
      down(1, center + Offset(from, 0f))
      for (i in 1..10) {
        val by = from + (to - from) * i / 10
        updatePointerTo(0, center - Offset(by, 0f))
        updatePointerTo(1, center + Offset(by, 0f))
        move()
      }
      if (lift) {
        advanceEventTime(300)
        up(0)
        up(1)
      }
    }
    compose.waitForIdle()
  }

  @Test
  fun `two fingers zoom it, and it plays on`() {
    showVideo()
    val whole = place()
    pinch(30f, 60f)
    val zoomed = place()
    assertEquals("twice as large", whole.width * 2, zoomed.width, whole.width * .1f)
    assertEquals(whole.height * 2, zoomed.height, whole.height * .1f)
    assertEquals(whole.center.x, zoomed.center.x, 2f)
    assertEquals(whole.center.y, zoomed.center.y, 2f)
    seenAndPlaying()
  }

  @Test
  fun `pinched below its size it goes with the fingers, and springs back`() {
    showVideo()
    val whole = place()
    pinch(60f, 30f, lift = false)
    assertTrue("smaller", place().width < whole.width * .95f)
    seenAndPlaying()
    pages.performTouchInput {
      up(0)
      up(1)
    }
    compose.waitForIdle()
    assertNear(whole, place())
    seenAndPlaying()
  }

  @Test
  fun `a double tap fills the screen with it, and another brings it back`() {
    showVideo()
    val whole = place()
    val window = compose.onNodeWithTag("viewer").fetchSemanticsNode().boundsInRoot
    pages.performTouchInput { doubleClick(center) }
    compose.waitForIdle()
    assertEquals("no bars above and below it", window.height, place().height, 1f)
    seenAndPlaying()
    pages.performTouchInput { doubleClick(center) }
    compose.waitForIdle()
    assertNear(whole, place())
    seenAndPlaying()
  }

  @Test
  fun `paused it stays paused, and its controls are away while it is zoomed`() {
    showVideo()
    pages.performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-play").performClick()
    compose.waitForIdle()
    assertFalse(clips.made.last().playing)
    // Beside the controls, which are in the middle or below.
    pages.performTouchInput { doubleClick(Offset(centerX, height * .3f)) }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-play").assertDoesNotExist()
    assertEquals("it is seen", 1f, opacity())
    assertFalse("and still paused", clips.made.last().playing)
    pages.performTouchInput { doubleClick(center) }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-play").assertExists()
    assertFalse(clips.made.last().playing)
  }

  @Test
  fun `zoomed, one finger moves it, and neither turns the page nor closes the viewer`() {
    showVideo(photo(2))
    pages.performTouchInput { doubleClick(center) }
    compose.waitForIdle()
    val before = place()
    pages.performTouchInput {
      down(center)
      repeat(10) { moveBy(Offset(-6f, 0f)) }
      // It rests, as nearly as a finger does: a move by nothing would not be told.
      moveBy(Offset(0f, .1f), delayMillis = 300)
      up()
    }
    compose.waitForIdle()
    assertEquals("as far as the finger", before.center.x - 60f, place().center.x, 2f)
    pages.performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertEquals(row(1), scene.stage.opened?.row)
    pages.performTouchInput {
      down(center)
      repeat(10) { moveBy(Offset(0f, 20f)) }
      up()
    }
    compose.waitForIdle()
    assertEquals(row(1), scene.stage.opened?.row)
    assertEquals("the same player all along", 1, clips.made.size)
    seenAndPlaying()
  }

  @Test
  fun `a zoomed motion photo moves where it is, as large as it is`() {
    show(photo(1, motion = true))
    pages.performTouchInput { doubleClick(center) }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-page").performTouchInput { down(center) }
    compose.mainClock.advanceTimeBy(1_000)
    frame()
    val window = compose.onNodeWithTag("viewer").fetchSemanticsNode().boundsInRoot
    assertEquals(window.height, place().height, 1f)
    seenAndPlaying()
  }
}
