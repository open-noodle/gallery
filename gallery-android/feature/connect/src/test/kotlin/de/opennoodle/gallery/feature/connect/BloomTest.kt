package de.opennoodle.gallery.feature.connect

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The intro, on the paused clock: specs/2026-12-03-android-sign-in-intro-design.md, "How it moves". */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class BloomTest {
  @get:Rule val compose = createComposeRule()

  private val actions = Actions()
  private val intro = Intro()
  private var shown by mutableStateOf(States.getValue("welcome"))
  private var dark by mutableStateOf(false)
  private var generation by mutableIntStateOf(0)

  /** The window is 412 by 915 dp at 1 px per dp. */
  private lateinit var view: View

  private fun show(name: String = "welcome", reduced: Boolean = false, paused: Boolean = true, of: ConnectFrame? = null) {
    shown = (of ?: States.getValue(name).first) to States.getValue(name).second
    compose.mainClock.autoAdvance = !paused
    compose.setContent {
      view = LocalView.current
      Window(DpSize(412.dp, 915.dp), dark, 1f, "en", reduced) { key(generation) { ConnectScreen(shown.first, shown.second, actions, intro = intro) } }
    }
  }

  private fun at(millis: Long) = compose.mainClock.advanceTimeBy(millis)

  private fun mark(): Rect = compose.onNodeWithTag("mark").fetchSemanticsNode().boundsInRoot

  /** The page as drawn now, 412 by 915. */
  private fun draw(): Bitmap {
    compose.waitForIdle()
    return Bitmap.createBitmap(412, 915, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
  }

  /** Whether the ivory button is on screen: its fill, beside the label. */
  private fun nextShown(): Boolean {
    val box = compose.onNodeWithTag("next").fetchSemanticsNode().boundsInRoot
    return Color(draw().getPixel((box.left + box.width / 8).toInt(), box.center.y.toInt())).luminance() > .6f
  }

  private fun window(): IntArray = draw().let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) } }

  /** The logo at rest: centred, 82 dp, its centre 68 dp above the name at 30% of the height, turning once a minute. */
  private fun assertAtRest() {
    val mark = mark()
    assertEquals(206f, mark.center.x, 1f)
    assertEquals(915 * .3f - 68, mark.center.y, 2f)
    val turned = Math.toRadians(((intro.ambient - 3600f).coerceAtLeast(0f) / 60_000f * 360f).toDouble())
    assertEquals(82f * (abs(cos(turned)) + abs(sin(turned))).toFloat(), mark.width, 2f)
  }

  @Test
  fun `the petals fly in, the logo rises above the name, then the form comes`() {
    show()
    at(600)
    // Still at the centre of the page and full size, the petals on their way.
    val early = mark()
    assertEquals(915 / 2f, early.center.y, 2f)
    assertTrue(early.width > 120f)
    assertFalse(nextShown())
    val before = window()
    at(100)
    assertFalse("still moving", before.contentEquals(window()))
    at(3800)
    assertAtRest()
    assertTrue(nextShown())
    at(300)
    assertTrue(intro.done)
    // Only what goes on for ever moves on: the logo turns at rest.
    at(10_000)
    assertAtRest()
  }

  @Test
  fun `a touch before the form ends the intro, and then the form takes taps`() {
    show()
    at(600)
    compose.onNodeWithTag("next").performClick()
    assertEquals(emptyList<String>(), actions.done)
    assertTrue(intro.done)
    at(32)
    assertAtRest()
    assertTrue(nextShown())
    compose.onNodeWithTag("next").performClick()
    assertEquals(listOf("find"), actions.done)
  }

  @Test
  fun `once the form is there, a tap goes straight through`() {
    show()
    at(3500)
    compose.onNodeWithTag("next").performClick()
    assertEquals(listOf("find"), actions.done)
    assertFalse(intro.done)
  }

  @Test
  fun `it plays once, not again back from the password, nor when the page is made anew`() {
    show()
    at(5000)
    assertTrue(intro.done)
    shown = States.getValue("password")
    at(1000)
    shown = States.getValue("welcome")
    at(1000)
    assertAtRest()
    assertTrue(nextShown())
    // A rotation makes the page anew; the model keeps the intro.
    generation++
    at(16)
    assertAtRest()
    assertTrue(nextShown())
  }

  @Test
  fun `with reduced motion everything is in its place at once`() {
    show(reduced = true)
    at(16)
    assertTrue(intro.done)
    assertAtRest()
    assertTrue(nextShown())
  }

  @Test
  fun `after the session ended only the name and the form arrive, the logo already in place`() {
    show(of = frame.copy(expired = true))
    at(16)
    assertAtRest()
    assertFalse(nextShown())
    compose.onNodeWithTag("again").assertExists()
    at(1900)
    assertTrue(nextShown())
    at(200)
    assertTrue(intro.done)
  }

  @Test
  fun `the page is the same in the light theme and the dark one`() {
    // Standing still, so the two are drawn alike.
    show(reduced = true, paused = false)
    compose.waitForIdle()
    val light = window()
    dark = true
    compose.waitForIdle()
    assertArrayEquals(light, window())
  }
}
