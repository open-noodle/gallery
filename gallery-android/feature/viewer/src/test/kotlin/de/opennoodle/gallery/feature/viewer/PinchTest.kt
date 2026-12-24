package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Letting go of a photo with two fingers, which never leave the screen at once. Where the photo is shows the box of a text in its middle. */
@RunWith(AndroidJUnit4::class)
class PinchTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene

  private fun show() {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = androidx.compose.runtime.remember { Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.texts.of(1).value = listOf(PhotoText("Pizza", .3f, .4f, .7f, .4f, .7f, .6f, .3f, .6f))
      scene.timelines.show(photo(1))
      scene.stage.open(TimelineScope.Main(), row(1))
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-text-button").performClick()
    settle()
  }

  private fun settle() {
    compose.mainClock.advanceTimeBy(2_000)
    compose.waitForIdle()
  }

  private fun touch(block: TouchInjectionScope.() -> Unit) = compose.onNodeWithTag("viewer-pages").performTouchInput(block)

  private fun box(): Rect = compose.onNodeWithTag("viewer-text-line").fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.toSize()) }

  /** Two fingers go apart around a spot at [x] of the width and [y] of the height: the first up and to the left, the second down and to the right. */
  private fun spread(x: Float = .5f, y: Float = .5f, steps: Int = 20) = touch {
    down(0, percentOffset(x - .05f, y - .04f))
    advanceEventTime(16)
    down(1, percentOffset(x + .05f, y + .04f))
    val by = percentOffset(.01f, .016f)
    repeat(steps) {
      updatePointerBy(0, -by)
      updatePointerBy(1, by)
      move(16)
    }
  }

  /** [first] leaves the screen, and the other finger 24 ms later. */
  private fun lift(first: Int) = touch {
    advanceEventTime(8)
    up(first)
    advanceEventTime(24)
    up(1 - first)
  }

  private fun assertStays(x: Float, first: Int) {
    show()
    val fitted = box()
    spread(x)
    compose.waitForIdle()
    val held = box()
    assertTrue("zoomed: $fitted to $held", held.width > fitted.width * 3)
    lift(first)
    settle()
    val rests = box()
    assertEquals("across: $held to $rests", held.center.x, rests.center.x, 2f)
    assertEquals("down: $held to $rests", held.center.y, rests.center.y, 2f)
    assertEquals("size: $held to $rests", held.width, rests.width, 2f)
  }

  @Test fun `after a pinch the photo stays where it is, the upper finger lifted first`() = assertStays(.5f, first = 0)

  @Test fun `after a pinch the photo stays where it is, the lower finger lifted first`() = assertStays(.5f, first = 1)

  @Test fun `after a pinch beside its middle the photo stays there too`() = assertStays(.6f, first = 0)

  @Test
  fun `a finger that moves on after the pinch still throws the photo`() {
    show()
    spread()
    touch {
      advanceEventTime(8)
      up(0)
      repeat(8) {
        updatePointerBy(1, percentOffset(-.03f, 0f))
        move(16)
      }
    }
    compose.waitForIdle()
    val held = box()
    touch { up(1) }
    settle()
    val rests = box()
    assertTrue("glides on: $held to $rests", rests.center.x < held.center.x - 20f)
  }

  @Test
  fun `a photo pulled down a little with two fingers comes back when they leave one after the other`() {
    show()
    val before = box()
    touch {
      down(0, percentOffset(.5f, .3f))
      // Past the slop, and slowly: not far or fast enough to close.
      repeat(8) {
        updatePointerBy(0, percentOffset(0f, .008f))
        move(16)
      }
      down(1, percentOffset(.5f, .8f))
      repeat(3) {
        updatePointerBy(0, Offset(0f, 1f))
        move(16)
      }
      up(0)
      repeat(3) {
        updatePointerBy(1, Offset(0f, 1f))
        move(16)
      }
      up(1)
    }
    settle()
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertEquals(row(1), scene.stage.opened?.row)
    assertEquals("$before to ${box()}", before.center.y, box().center.y, 2f)
  }

  /** One finger moves quickly by [step] of the height at a time. A second one touches the screen on the way, and leaves it just before the first. */
  private fun flick(step: Float) = touch {
    val by = percentOffset(0f, step)
    down(0, percentOffset(.5f, .5f))
    // Past the slop, before the second finger would make it a pinch. All of it is too short to count by its length.
    repeat(5) {
      updatePointerBy(0, by)
      move(8)
    }
    down(1, percentOffset(.6f, .6f))
    repeat(2) {
      updatePointerBy(0, by)
      updatePointerBy(1, by)
      move(8)
    }
    up(1)
    updatePointerBy(0, by)
    move(8)
    up(0)
  }

  @Test
  fun `a quick pull down closes the photo, also when a second finger touched the screen and has just left it`() {
    show()
    flick(.01f)
    settle()
    assertNull("closed", scene.stage.opened)
  }

  @Test
  fun `a quick pull up opens the details, also when a second finger touched the screen and has just left it`() {
    show()
    flick(-.01f)
    settle()
    compose.onNodeWithTag("viewer-details").assertIsDisplayed()
  }

  @Test
  fun `a zoomed photo stays where it is when the touch is cancelled just after a second finger came`() {
    show()
    spread()
    lift(0)
    settle()
    val held = box()
    touch {
      down(0, percentOffset(.2f, .3f))
      repeat(2) { move(8) }
      down(1, percentOffset(.8f, .7f))
      // The middle between them stays where it is.
      repeat(3) {
        updatePointerBy(0, Offset(-1f, 0f))
        updatePointerBy(1, Offset(1f, 0f))
        move(8)
      }
      cancel()
    }
    settle()
    assertEquals("across: $held to ${box()}", held.center.x, box().center.x, 2f)
    assertEquals("down: $held to ${box()}", held.center.y, box().center.y, 2f)
  }

  @Test
  fun `a photo lower than the screen stays in the middle of its height while it is zoomed beside it, and once let go`() {
    show()
    val fitted = box()
    // A few steps: still lower than the screen.
    spread(y = .42f, steps = 4)
    compose.waitForIdle()
    val held = box()
    assertTrue("zoomed: $fitted to $held", held.width > fitted.width * 1.5f)
    assertEquals("held: $fitted to $held", fitted.center.y, held.center.y, 2f)
    lift(0)
    settle()
    assertEquals("let go: $held to ${box()}", held.center.y, box().center.y, 2f)
  }

  @Test
  fun `a photo lower than the screen stays in the middle of its height when only one of the fingers moves`() {
    show()
    val fitted = box()
    touch {
      down(0, percentOffset(.45f, .5f))
      advanceEventTime(16)
      down(1, percentOffset(.55f, .42f))
      repeat(8) {
        updatePointerBy(1, percentOffset(.01f, -.016f))
        move(16)
      }
    }
    compose.waitForIdle()
    val held = box()
    assertTrue("zoomed: $fitted to $held", held.width > fitted.width * 1.3f)
    assertEquals("held: $fitted to $held", fitted.center.y, held.center.y, 2f)
    lift(0)
    settle()
    assertEquals("let go: $held to ${box()}", held.center.y, box().center.y, 2f)
  }

  @Test
  fun `one finger still pulls a zoomed photo past its edge, a second one does not make it leap, and it springs back`() {
    show()
    val fitted = box()
    spread(steps = 4)
    lift(0)
    settle()
    touch {
      down(0, percentOffset(.5f, .4f))
      repeat(10) {
        updatePointerBy(0, percentOffset(0f, .02f))
        move(16)
      }
    }
    compose.waitForIdle()
    val pulled = box()
    assertTrue("pulled: $fitted to $pulled", pulled.center.y > fitted.center.y + 10f)
    touch {
      down(1, percentOffset(.5f, .4f))
      repeat(2) {
        updatePointerBy(0, Offset(0f, 1f))
        updatePointerBy(1, Offset(0f, -1f))
        move(16)
      }
    }
    compose.waitForIdle()
    assertEquals("two fingers: $pulled to ${box()}", pulled.center.y, box().center.y, 2f)
    lift(1)
    settle()
    assertEquals("let go: $pulled to ${box()}", fitted.center.y, box().center.y, 2f)
  }

  @Test
  fun `pinched below its size a photo goes with the fingers, and comes back`() {
    show()
    val fitted = box()
    touch {
      down(0, percentOffset(.2f, .4f))
      advanceEventTime(16)
      down(1, percentOffset(.8f, .5f))
      repeat(8) {
        updatePointerBy(0, percentOffset(.02f, .02f))
        updatePointerBy(1, percentOffset(-.02f, .02f))
        move(16)
      }
    }
    compose.waitForIdle()
    val held = box()
    assertTrue("smaller: $fitted to $held", held.width < fitted.width)
    assertTrue("with the fingers: $fitted to $held", held.center.y > fitted.center.y + 10f)
    lift(0)
    settle()
    assertEquals("$held to ${box()}", fitted.center.y, box().center.y, 2f)
    assertEquals("$held to ${box()}", fitted.width, box().width, 2f)
  }
}
