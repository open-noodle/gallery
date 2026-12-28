package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Back on a zoomed photo leaves the viewer, as on one that is not (`asset_viewer.page.dart`, whose `PopScope` asks for no zoom). */
@RunWith(AndroidJUnit4::class)
class BackZoomedTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene
  private val dark = Paint().apply { color = Color.DKGRAY }
  private val dispatcher get() = compose.activity.onBackPressedDispatcher
  private val pages get() = compose.onNodeWithTag("viewer-pages")

  @Before
  fun open() {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember { Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.timelines.show(photo(1), photo(2))
      val places = scene.places
      scene.stage.open(TimelineScope.Main(), row(1), { places })
    }
    compose.waitForIdle()
  }

  private fun zoom() {
    pages.performTouchInput { doubleClick(center) }
    compose.waitForIdle()
    // Its bars are away over a zoomed photo only.
    compose.onNodeWithTag("viewer-back").assertDoesNotExist()
  }

  private fun back() {
    compose.runOnIdle { dispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  /**
   * The window as it is drawn now. The photos are dark up to three eighths of their width: that edge tells where a photo is that fills the
   * screen, and how large.
   */
  private fun shot(): Bitmap = compose.runOnUiThread {
    for (it in scene.pictures.made) if (!it.isRecycled) Canvas(it).drawRect(0f, 0f, it.width * 3 / 8f, it.height.toFloat(), dark)
    val view = compose.activity.window.decorView
    Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
  }

  @Test
  fun `one back closes the viewer over a zoomed photo`() {
    zoom()
    back()
    assertNull(scene.stage.opened)
    compose.onNodeWithTag("viewer").assertDoesNotExist()
    assertNull("its tile is there again", scene.places.hidden)
  }

  @Test
  fun `it flies home from its zoomed place`() {
    // Below the photo when it is not zoomed.
    fun low(shot: Bitmap) = shot.getPixel(shot.width / 2, shot.height * 8 / 10)
    val ground = low(shot())
    zoom()
    val zoomed = shot()
    assertNotEquals(ground, low(zoomed))
    compose.mainClock.autoAdvance = false
    compose.runOnUiThread { dispatcher.onBackPressed() }
    // The first frame that is another one: a leap would be seen there.
    val leaving = generateSequence { compose.mainClock.advanceTimeByFrame().let { shot() } }.take(10).firstOrNull { !it.sameAs(zoomed) }
    assertNotNull("on its way", leaving)
    assertEquals("still about as large as it was", low(zoomed), low(leaving!!))
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    assertNull(scene.stage.opened)
  }

  @Test
  fun `a back gesture pulls the zoomed photo, and leaves it as large as it was when it is taken back`() {
    val whole = shot()
    zoom()
    val zoomed = shot()
    assertTrue("it is seen that it is zoomed", !zoomed.sameAs(whole))
    fun at(progress: Float) = BackEventCompat(0f, 400f, progress, BackEventCompat.EDGE_LEFT)
    compose.runOnIdle {
      dispatcher.dispatchOnBackStarted(at(0f))
      dispatcher.dispatchOnBackProgressed(at(.6f))
    }
    compose.waitForIdle()
    assertTrue("it goes with the finger", !shot().sameAs(zoomed))
    compose.onNodeWithTag("viewer-back").assertDoesNotExist()
    compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
    compose.waitForIdle()
    assertNotNull(scene.stage.opened)
    assertTrue("as large, and moved by nothing but a finger", shot().sameAs(zoomed))
    back()
    assertNull(scene.stage.opened)
  }

  @Test
  fun `its details go first, also when it is zoomed above them`() {
    pages.performTouchInput { swipeUp() }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertExists()
    val above = shot()
    pages.performTouchInput { doubleClick(center.copy(y = height * .2f)) }
    compose.waitForIdle()
    assertTrue("it is zoomed", !shot().sameAs(above))
    back()
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    assertEquals(row(1), scene.stage.opened?.row)
    back()
    assertNull(scene.stage.opened)
  }
}
