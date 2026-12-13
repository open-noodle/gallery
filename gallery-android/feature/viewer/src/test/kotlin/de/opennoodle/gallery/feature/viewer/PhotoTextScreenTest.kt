package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The text the server read in a photo, over it in the viewer (`ocr_overlay.widget.dart`, `ocr_toggle_button.widget.dart`): a button
 * on photos that have some, boxes on the words, and the words of one box to select and copy.
 */
@RunWith(AndroidJUnit4::class)
class PhotoTextScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene

  /** In the middle of the photo, where a tap at the middle of the screen lands. */
  private val pizza = PhotoText("Pizza", .3f, .4f, .7f, .4f, .7f, .6f, .3f, .6f)
  private val exit = PhotoText("Exit", .05f, .05f, .2f, .05f, .2f, .12f, .05f, .12f)

  private fun show(vararg photos: AssetDetails, prepare: Scene.() -> Unit = {}) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = androidx.compose.runtime.remember { Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.prepare()
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), row(photos.first().ref.row.low))
    }
    compose.waitForIdle()
  }

  private fun Scene.texts(n: Long, vararg lines: PhotoText) {
    texts.of(n).value = lines.toList()
  }

  private fun button() = compose.onNodeWithTag("viewer-text-button")

  private fun toggle() {
    button().performClick()
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
  }

  private fun tap(at: (androidx.compose.ui.test.TouchInjectionScope) -> Offset) {
    compose.onNodeWithTag("viewer-pages").performTouchInput { click(at(this)) }
    // A tap is told from a double tap once the time for a second one has passed.
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
  }

  private fun lines() = compose.onAllNodesWithTag("viewer-text-line")

  /** Not cut to the screen, as `boundsInRoot` is: a zoomed box reaches past it. */
  private fun SemanticsNodeInteraction.bounds() = fetchSemanticsNode().let { androidx.compose.ui.geometry.Rect(it.positionInRoot, it.size.toSize()) }

  private fun isOn() = button().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true

  private fun labelShown() = compose.onAllNodesWithTag("viewer-text-label").fetchSemanticsNodes().isNotEmpty()

  @Test
  fun `a photo of the server's with text has the button, off, which says what it does`() {
    show(photo(1)) { texts(1, pizza) }
    button().assertIsDisplayed().assertContentDescriptionEquals("Show text recognition")
    assertFalse(isOn())
    lines().assertCountEquals(0)
  }

  @Test
  fun `no button on a photo without text, on a video, or on a photo only on this phone, which are not asked about`() {
    show(photo(1), photo(2, kind = AssetKind.Video), photo(3, remote = false, device = true)) { texts(2, pizza) }
    button().assertDoesNotExist()
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.mainClock.advanceTimeBy(2_000)
    // The bars stay from the photo before.
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    button().assertDoesNotExist()
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.mainClock.advanceTimeBy(2_000)
    assertEquals(row(3), scene.stage.opened?.row)
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    button().assertDoesNotExist()
    assertEquals(listOf(RemoteId(1, 1)), scene.texts.asked.distinct())
  }

  @Test
  fun `text that a sync brings while the photo is open brings the button, and text that goes takes it`() {
    show(photo(1))
    button().assertDoesNotExist()
    compose.runOnIdle { scene.texts(1, pizza) }
    compose.waitForIdle()
    button().assertIsDisplayed()
    toggle()
    // The page was there before its text: a tap chooses the box all the same, and leaves the bars.
    tap { it.center }
    assertTrue(labelShown())
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    compose.runOnIdle { scene.texts(1) }
    compose.waitForIdle()
    button().assertDoesNotExist()
    lines().assertCountEquals(0)
  }

  @Test
  fun `the button shows the boxes and hides them again`() {
    show(photo(1)) { texts(1, pizza, exit) }
    toggle()
    button().assertIsSelected().assertContentDescriptionEquals("Hide text recognition")
    compose.onNodeWithTag("viewer-text").assertExists()
    lines().assertCountEquals(2)
    toggle()
    assertFalse(isOn())
    lines().assertCountEquals(0)
  }

  @Test
  fun `a tap on a box shows its words to select and copy and leaves the bars, and on it again or beside every box lets go`() {
    show(photo(1)) { texts(1, pizza, exit) }
    toggle()
    tap { it.center }
    assertTrue(labelShown())
    compose.onNodeWithText("Pizza").assertIsDisplayed()
    lines()[0].assertIsSelected()
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    tap { it.center }
    assertFalse("the same box again", labelShown())
    tap { it.center }
    assertTrue(labelShown())
    // Below the photo, where no box is.
    tap { it.percentOffset(.5f, .92f) }
    assertFalse("beside every box", labelShown())
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    button().assertIsSelected()
  }

  @Test
  fun `TalkBack reads each box's words, and selects one without seeing it`() {
    show(photo(1)) { texts(1, pizza, exit) }
    toggle()
    val read = lines().fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)?.single() }
    assertEquals(listOf("Pizza", "Exit"), read)
    lines()[1].performSemanticsAction(SemanticsActions.OnClick)
    compose.waitForIdle()
    lines()[1].assertIsSelected()
    compose.onNodeWithText("Exit").assertIsDisplayed()
  }

  @Test
  fun `swiping to another photo turns the text off`() {
    show(photo(1), photo(2)) {
      texts(1, pizza)
      texts(2, exit)
    }
    toggle()
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.mainClock.advanceTimeBy(2_000)
    compose.waitForIdle()
    assertEquals(row(2), scene.stage.opened?.row)
    button().assertIsDisplayed()
    assertFalse(isOn())
    lines().assertCountEquals(0)
  }

  @Test
  fun `the boxes stay on the words while the photo is zoomed and moved`() {
    show(photo(1)) { texts(1, pizza) }
    toggle()
    val fitted = lines()[0].bounds()
    compose.onNodeWithTag("viewer-pages").performTouchInput { doubleClick(center) }
    compose.mainClock.advanceTimeBy(2_000)
    compose.waitForIdle()
    val zoomed = lines()[0].bounds()
    // Zoomed to fill the screen's height around its middle, where the box is.
    assertTrue("$fitted to $zoomed", zoomed.width > fitted.width * 2.4f)
    assertEquals("$fitted to $zoomed", fitted.center.x, zoomed.center.x, 2f)
    assertEquals("$fitted to $zoomed", fitted.center.y, zoomed.center.y, 2f)
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipe(center, center - Offset(150f, 0f), 400) }
    compose.mainClock.advanceTimeBy(2_000)
    compose.waitForIdle()
    val moved = lines()[0].bounds()
    assertTrue("$zoomed to $moved", moved.center.x < zoomed.center.x - 50f)
    assertEquals(zoomed.width, moved.width, 2f)
  }
}
