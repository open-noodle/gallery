package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A video over the window being made again (the phone turns, the theme changes): the player goes from one window to the next. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class VideoTurnTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private class Owner : LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
  }

  private val restoration by lazy { StateRestorationTester(compose) }
  private val clips = FakeClips()

  /** The time a kept video has. */
  private val time = TestScope()
  private val keeper = KeptClip(time)
  private var madeAgain = false
  private var settings = ViewerSettings(loop = false)
  private lateinit var owner: Owner
  private lateinit var scene: Scene

  private val film = photo(1, kind = AssetKind.Video)
  private val second = photo(2, kind = AssetKind.Video)

  private fun show(vararg photos: AssetDetails) {
    restoration.setContent {
      val scope = rememberCoroutineScope()
      CompositionLocalProvider(LocalLifecycleOwner provides remember { Owner().also { owner = it } }) {
        Window {
          val made = remember { Scene(scope, given = clips, kept = keeper, isMadeAgain = { madeAgain }).also { scene = it; it.settings.value = settings } }
          ViewerOverlay(made.stage, { made.covers = it })
        }
      }
    }
    compose.runOnIdle {
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), photos.first().ref.row)
    }
    compose.waitForIdle()
  }

  /**
   * The phone turns: the window goes to be made again, and the next one shows [photos]; none: its list is still being read.
   * [between]: after the one, before the other.
   */
  private fun turn(vararg photos: AssetDetails, between: () -> Unit = {}) {
    val saved = compose.runOnIdle {
      madeAgain = true
      owner.lifecycle.currentState = Lifecycle.State.CREATED
      scene.stage.opened!!.save()
    }
    restoration.emulateSavedInstanceStateRestore()
    compose.runOnIdle {
      madeAgain = false
      between()
      if (photos.isNotEmpty()) scene.timelines.show(*photos)
      scene.stage.restore(OpenPhoto.restore(saved))
    }
    compose.waitForIdle()
  }

  private fun leave() {
    compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }
    compose.waitForIdle()
  }

  private fun come() {
    compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
    compose.waitForIdle()
  }

  /** A video opens without its bars: a tap brings them. */
  private fun bars() {
    compose.onNodeWithTag("viewer-pages").performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
  }

  private fun press(tag: String) {
    compose.onNodeWithTag(tag).performClick()
    compose.waitForIdle()
  }

  private fun back() {
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  /** The one clip there was goes on: the same, given to the next window, never paused on the way. */
  private fun assertGoesOn(starts: Int = 2) {
    val clip = clips.made.single()
    assertEquals("given to each window", starts, clip.starts)
    assertEquals(0, clip.released)
    assertTrue("it plays", clip.playing)
    assertFalse("${clip.asked}", "pause" in clip.asked)
  }

  private fun assertReleased(clip: FakeClip = clips.made.first()) {
    assertEquals("released once", 1, clip.released)
    assertFalse(clip.playing)
  }

  @Test
  fun `a video that plays goes on in the next window, whatever autoplay says`() {
    settings = settings.copy(autoplay = false)
    show(film)
    bars()
    press("viewer-play")
    clips.made.single().asked.clear()
    turn(film)
    assertGoesOn()
    bars()
    compose.onNodeWithTag("viewer-play").assertContentDescriptionEquals("Pause")
  }

  @Test
  fun `a paused one stays paused, also with autoplay`() {
    show(film)
    bars()
    press("viewer-play")
    val clip = clips.made.single()
    assertFalse(clip.playing)
    clip.asked.clear()
    turn(film)
    assertEquals(2, clip.starts)
    assertFalse("${clip.asked}", "play" in clip.asked)
    bars()
    compose.onNodeWithTag("viewer-play").assertContentDescriptionEquals("Play")
  }

  @Test
  fun `one that ended stays ended, and plays again when asked`() {
    show(film)
    val clip = clips.made.single()
    compose.runOnIdle { clip.end() }
    clip.asked.clear()
    turn(film)
    assertEquals(2, clip.starts)
    assertFalse("${clip.asked}", "play" in clip.asked)
    bars()
    press("viewer-play")
    assertTrue(clip.playing)
  }

  @Test
  fun `a muted one stays muted`() {
    show(film)
    bars()
    press("viewer-sound")
    val clip = clips.made.single()
    assertTrue(clip.muted)
    turn(film)
    assertGoesOn()
    assertTrue(clip.muted)
    bars()
    compose.onNodeWithTag("viewer-sound").assertContentDescriptionEquals("Unmute")
  }

  private fun openDetails() {
    bars()
    compose.onNodeWithTag("viewer-pages").performTouchInput {
      down(center)
      repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, -40f)) }
      up()
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertExists()
  }

  @Test
  fun `held by its details it stays held, and plays on once they close`() {
    show(film)
    openDetails()
    val clip = clips.made.single()
    assertFalse("the details hold it", clip.playing)
    clip.asked.clear()
    turn(film)
    compose.onNodeWithTag("viewer-details").assertExists()
    assertFalse("${clip.asked}", "play" in clip.asked)
    back()
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    assertEquals(0, clip.released)
    assertTrue(clip.playing)
  }

  @Test
  fun `a finger on the bar as the phone turns leaves it playing`() {
    show(film)
    bars()
    compose.onNodeWithTag("viewer-seek").performTouchInput {
      down(center)
      repeat(5) { moveBy(androidx.compose.ui.geometry.Offset(20f, 0f)) }
    }
    compose.waitForIdle()
    val clip = clips.made.single()
    assertFalse("the finger holds it", clip.playing)
    turn(film)
    assertEquals(2, clip.starts)
    assertTrue(clip.playing)
  }

  @Test
  fun `the sound taken by another app between the windows is not taken back`() {
    show(film)
    val clip = clips.made.single()
    clip.asked.clear()
    turn(film) { clip.interrupt() }
    assertEquals(2, clip.starts)
    assertFalse(clip.playing)
    assertFalse("${clip.asked}", "play" in clip.asked)
  }

  @Test
  fun `turned twice before it is there again, and once more after, it is still the one video`() {
    show(film)
    clips.made.single().asked.clear()
    turn()
    assertEquals("its list is still being read", 1, clips.made.single().starts)
    turn(film)
    assertGoesOn()
    turn(film)
    assertGoesOn(starts = 3)
  }

  @Test
  fun `the app left, turned meanwhile, and there again, it plays on`() {
    show(film)
    val clip = clips.made.single()
    leave()
    assertFalse(clip.playing)
    turn(film)
    assertEquals(2, clip.starts)
    assertEquals(0, clip.released)
    assertTrue(clip.playing)
  }

  @Test
  fun `the app left and there again in the next window, it pauses and plays as ever`() {
    show(film)
    turn(film)
    val clip = clips.made.single()
    leave()
    assertFalse(clip.playing)
    come()
    assertTrue(clip.playing)
    assertEquals(0, clip.released)
  }

  @Test
  fun `after a turn a swipe lets go of it, and the next video is its own`() {
    show(film, second)
    compose.runOnIdle { clips.made.single().end() }
    turn(film, second)
    assertEquals(1, clips.made.size)
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertReleased()
    assertEquals(2, clips.made.size)
    assertTrue("the next one plays, though the first had ended", clips.made[1].playing)
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeRight() }
    compose.waitForIdle()
    assertEquals("the first is opened anew", 3, clips.made.size)
    assertReleased()
    assertReleased(clips.made[1])
    assertTrue(clips.made[2].playing)
  }

  @Test
  fun `closed before the video is there again, the viewer lets go of it`() {
    show(film)
    turn()
    compose.runOnIdle { scene.stage.close() }
    assertReleased()
  }

  @Test
  fun `another photo in the next window lets go of it`() {
    show(film, photo(3))
    turn()
    compose.runOnIdle {
      scene.stage.open(TimelineScope.Main(), row(3))
      scene.timelines.show(film, photo(3))
    }
    compose.waitForIdle()
    assertReleased()
    assertEquals("a picture is open, not the video", 1, clips.made.size)
  }

  @Test
  fun `the next window left before the video is there again lets go of it`() {
    show(film)
    turn()
    assertEquals(0, clips.made.single().released)
    leave()
    assertReleased()
  }

  @Test
  fun `a next window without its list for five seconds lets go of it`() {
    show(film)
    turn()
    compose.runOnIdle { time.advanceTimeBy(4_900) }
    assertEquals(0, clips.made.single().released)
    compose.runOnIdle { time.advanceTimeBy(200) }
    assertReleased()
  }

  @Test
  fun `the moving part of a motion photo goes with its window`() {
    show(photo(1, motion = true))
    press("viewer-motion")
    assertTrue(clips.made.single().playing)
    turn(photo(1, motion = true))
    assertReleased()
    assertFalse(keeper.isFor(row(1)))
  }

  @Test
  fun `one that could not be played goes with its window, and is tried again`() {
    show(film)
    compose.runOnIdle { clips.made.single().fail() }
    turn(film)
    assertReleased()
    assertEquals(2, clips.made.size)
    assertTrue(clips.made[1].playing)
  }

  @Test
  fun `without a turn it is as before`() {
    show(film)
    val clip = clips.made.single()
    leave()
    assertFalse(clip.playing)
    come()
    assertTrue(clip.playing)
    assertNotNull(clip.listener)
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    assertReleased()
    assertEquals(1, clip.starts)
  }
}
