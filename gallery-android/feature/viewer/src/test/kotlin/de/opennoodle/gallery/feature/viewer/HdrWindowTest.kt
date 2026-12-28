package de.opennoodle.gallery.feature.viewer

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerSettings
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The window's color mode while photos with and without a gain map are open (#1475). */
@RunWith(AndroidJUnit4::class)
class HdrWindowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene

  private fun show(vararg photos: AssetDetails, on: Boolean = true, prepare: Scene.() -> Unit = {}) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember { Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.settings.value = ViewerSettings(hdr = on)
      scene.prepare()
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), photos.first().ref.row)
    }
    compose.waitForIdle()
  }

  private fun pages(what: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) {
    compose.onNodeWithTag("viewer-pages").performTouchInput(what)
    compose.waitForIdle()
  }

  private fun assertHdr(why: String = "") = assertEquals(why, ActivityInfo.COLOR_MODE_HDR, compose.activity.window.colorMode)
  private fun assertAsBefore(why: String = "") = assertEquals(why, ActivityInfo.COLOR_MODE_DEFAULT, compose.activity.window.colorMode)

  @Test
  fun `an HDR photo makes the window HDR where it is asked for, and at once when it is changed`() {
    show(photo(1), on = false) { pictures.hdr += row(1) }
    assertAsBefore("off")
    compose.runOnIdle { scene.settings.value = ViewerSettings(hdr = true) }
    compose.waitForIdle()
    assertHdr("on")
  }

  @Test
  fun `an SDR photo leaves the window as it is`() {
    show(photo(1))
    assertAsBefore()
  }

  @Test
  fun `the window follows the photo a swipe settles on, back and forth`() {
    show(photo(1), photo(2)) { pictures.hdr += row(1) }
    repeat(2) {
      assertHdr("the first, time $it")
      pages { swipeLeft() }
      assertAsBefore("the second, time $it")
      pages { swipeRight() }
    }
    assertHdr("the first again")
  }

  @Test
  fun `held - from one HDR photo to another nothing changes, also while the next one's preview is on its way`() {
    show(photo(1), photo(2)) {
      pictures.hdr += listOf(row(1), row(2))
      pictures.heldPreviews[row(2)] = CompletableDeferred()
    }
    pages { swipeLeft() }
    assertEquals(row(2), scene.stage.opened?.row)
    assertHdr("its preview is on its way")
    compose.runOnIdle { scene.pictures.heldPreviews[row(2)]!!.complete(Unit) }
    compose.waitForIdle()
    assertHdr("and is HDR too")
  }

  @Test
  fun `held - a next photo that turns out to be SDR, or cannot be had, ends it`() {
    show(photo(1), photo(2), photo(3)) {
      pictures.hdr += row(1)
      pictures.heldPreviews[row(2)] = CompletableDeferred()
    }
    pages { swipeLeft() }
    assertHdr("not known yet")
    compose.runOnIdle { scene.pictures.heldPreviews[row(2)]!!.completeExceptionally(IllegalStateException("not there")) }
    compose.waitForIdle()
    assertAsBefore("it could not be had")
  }

  @Test
  fun `it stays HDR while it is zoomed and while its details are open`() {
    show(photo(1)) { pictures.hdr += row(1) }
    pages { doubleClick(center) }
    assertHdr("zoomed")
    pages { doubleClick(center) }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:OpenInfo").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertIsDisplayed()
    assertHdr("details")
  }

  /** The viewer goes with its window and is there again in the next one, whose previews wait until [then]. */
  private fun turned(vararg photos: AssetDetails, prepare: Scene.() -> Unit, then: () -> Unit) {
    val restoration = StateRestorationTester(compose)
    restoration.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember { if (::scene.isInitialized) scene else Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.settings.value = ViewerSettings(hdr = true)
      scene.prepare()
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), photos.first().ref.row)
    }
    compose.waitForIdle()
    scene.pictures.heldPreviews[photos.first().ref.row] = CompletableDeferred()
    restoration.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    then()
  }

  @Test
  fun `turned - the next window is HDR before the photo's preview is there, and stays so`() = turned(photo(1), prepare = { pictures.hdr += row(1) }) {
    assertHdr("its preview is on its way")
    compose.runOnIdle { scene.pictures.heldPreviews[row(1)]!!.complete(Unit) }
    compose.waitForIdle()
    assertHdr("it came")
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    assertAsBefore("the viewer is closed")
  }

  @Test
  fun `turned - a photo whose picture came from the window before is followed as any other`() {
    val restoration = StateRestorationTester(compose)
    val keeper = KeptPicture()
    restoration.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember { if (::scene.isInitialized) scene else Scene(scope, isMadeAgain = { true }, keptPicture = keeper).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.settings.value = ViewerSettings(hdr = true)
      scene.pictures.hdr += row(2)
      scene.timelines.show(photo(1), photo(2))
      scene.stage.open(TimelineScope.Main(), row(1))
    }
    compose.waitForIdle()
    restoration.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertAsBefore("SDR")
    pages { swipeLeft() }
    assertHdr("the next one")
    pages { swipeRight() }
    assertAsBefore("SDR again")
  }

  @Test
  fun `turned - over an SDR photo the next window is not HDR`() = turned(photo(1), prepare = { }) { assertAsBefore() }

  @Test
  fun `turned - when its photo cannot be shown any more, the next window is given back`() = turned(photo(1), prepare = { pictures.hdr += row(1) }) {
    compose.runOnIdle { scene.pictures.heldPreviews[row(1)]!!.completeExceptionally(IllegalStateException("gone")) }
    compose.waitForIdle()
    assertAsBefore()
  }

  @Test
  fun `closing - a drag down keeps it until the viewer closes, and then the window is as before`() {
    show(photo(1)) { pictures.hdr += row(1) }
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag("viewer-pages").performTouchInput {
      down(center)
      repeat(5) { moveBy(androidx.compose.ui.geometry.Offset(0f, 60f)) }
    }
    compose.mainClock.advanceTimeByFrame()
    assertHdr("held by the finger")
    compose.onNodeWithTag("viewer-pages").performTouchInput { up() }
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeByFrame()
    assertAsBefore("it flies back")
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    assertNull(scene.stage.opened)
    assertAsBefore("it is closed")
  }

  @Test
  fun `closing - at once, as when the session ends, gives the window back`() {
    show(photo(1)) { pictures.hdr += row(1) }
    assertHdr()
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    assertAsBefore()
  }

  @Test
  fun `video - its poster may have a gain map, and the window stays as it is`() {
    show(photo(1, kind = AssetKind.Video)) { pictures.hdr += row(1) }
    assertAsBefore()
  }

  @Test
  fun `slideshow - over an HDR photo the window is as before, and HDR again after it`() {
    show(photo(1)) { pictures.hdr += row(1) }
    compose.runOnIdle { scene.stage.play(TimelineScope.Main()) }
    compose.waitForIdle()
    assertAsBefore("it plays")
    compose.runOnIdle { scene.stage.stopShow() }
    compose.waitForIdle()
    assertHdr("it was stopped")
  }
}
