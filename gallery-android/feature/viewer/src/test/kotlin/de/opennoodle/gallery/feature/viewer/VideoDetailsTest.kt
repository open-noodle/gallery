package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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

  /** The video's own opacity over its poster, as its layer has it now. */
  private fun opacity(): Float {
    val layer = compose.onNodeWithTag("viewer-clip").fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier }
      .filterIsInstance<InspectableValue>().single { it.nameFallback == "graphicsLayer" }
    @Suppress("UNCHECKED_CAST")
    val block = layer.inspectableElements.single { it.name == "block" }.value as GraphicsLayerScope.() -> Unit
    return compose.runOnIdle { GraphicsLayerScope().apply(block).alpha }
  }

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
    compose.onNodeWithTag("viewer-details").assertExists()
    assertEquals("they hold it", false, clips.made.last().playing)
  }

  /** [from]: how far below the panel's top the finger goes down. */
  private fun swipeDetailsAway(from: Float) {
    compose.onNodeWithTag("viewer-details").performTouchInput {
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
    val small = place()
    // The details take 56% of the height, and the picture is in the middle of the rest. It fits there as it is.
    assertEquals(whole.width, small.width, 1f)
    assertEquals(whole.height, small.height, 1f)
    assertEquals(window.center.x, small.center.x, 1f)
    assertEquals(window.height * .22f, small.center.y, 1f)
    swipeDetailsAway(from = 100f)
    assertEquals(whole, place())
  }

  @Test
  fun `too high for the room above its details, it gets as small as it has to, and grows back with them`() {
    // The picture is 4:3, and so 60% as high as this window.
    showVideo(size = DpSize(400.dp, 500.dp))
    val whole = place()
    openDetails()
    val window = compose.onNodeWithTag("viewer").fetchSemanticsNode().boundsInRoot
    val small = place()
    assertEquals("it fills the room", window.height * .44f, small.height, 1f)
    assertEquals("in its own shape", whole.width / whole.height, small.width / small.height, .02f)
    assertEquals(window.center.x, small.center.x, 1f)
    assertEquals(window.height * .22f, small.center.y, 1f)
    swipeDetailsAway(from = 100f)
    assertEquals(whole, place())
  }

  @Test
  fun `beside its details, it gets as narrow as it has to`() {
    showVideo(size = DpSize(Phone.height, Phone.width))
    openDetails()
    assertEquals("it fills the room", room(), place().width, 1f)
    assertEquals(room() / 2, place().center.x, 1f)
  }

  @Test
  fun `narrow enough, it is as large beside its details`() {
    showVideo(size = DpSize(1200.dp, 300.dp))
    val whole = place()
    openDetails()
    assertTrue("there is more room than it needs", room() > whole.width)
    assertEquals(whole.width, place().width, 1f)
    assertEquals(whole.height, place().height, 1f)
    assertEquals("in the middle of the room", room() / 2, place().center.x, 1f)
  }

  /** How wide the window is beside the details. */
  private fun room(): Float {
    fun width(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.width
    return width("viewer") - width("viewer-details")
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

  /** Let go early, the panel springs away on its own: it must end where it was before, and not where it was when the panel went. */
  @Test
  fun `flicked away beside the video, they leave it exactly where it was`() {
    showVideo(size = DpSize(Phone.height, Phone.width))
    val whole = place()
    openDetails()
    assertTrue("it makes room for them", place().center.x < whole.center.x)
    compose.onNodeWithTag("viewer-details").performTouchInput {
      down(center)
      repeat(6) { moveBy(Offset(15f, 0f)) }
      up()
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    assertEquals(whole, place())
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
