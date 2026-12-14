package de.opennoodle.gallery.feature.shell

import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performTouchInput
import de.opennoodle.gallery.ui.motion.Haptic
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.math.abs

/** The motions the shell owns, frame by frame: middle, end, interrupted, reduced, and each haptic once. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1400dp-h1400dp-mdpi")
class ShellMotionTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val stage = ShellStage()
  private lateinit var view: View

  private fun show(reduced: Boolean = false) {
    compose.setContent { Window(reduced = reduced, onView = { view = it }) { stage.Show() } }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
  }

  private fun tab(tab: Tab) = compose.onNodeWithTag("tab:$tab")

  private fun seen(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

  private fun frame() {
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  private fun change(block: () -> Unit) {
    compose.runOnIdle(block)
    frame()
  }

  private fun frames(count: Int, value: () -> Float): List<Float> = List(count) {
    frame()
    value()
  }

  private fun bar() = seen("dock-tabs").width.value

  private fun fold() = stage.hosts.getValue(Tab.Photos).dock.scrolled(100f, 1000f)

  private fun unfold() = stage.hosts.getValue(Tab.Photos).dock.unfold()

  // Dock

  @Test
  fun `the dock folds on one spring that overshoots once and rests`() {
    show()
    val was = view.lastHaptic
    change(::fold)
    val widths = frames(70, ::bar)
    assertTrue("moves at once: ${widths.take(4)}", widths[2] < 371f)
    assertTrue("in between: $widths", widths.any { it in 120f..300f })
    assertTrue("springy: ${widths.min()}", widths.min() < 50f)
    assertTrue("by no more than the spring: ${widths.min()}", widths.min() > 25f)
    assertEquals(56f, widths.last(), 1f)
    assertEquals("scrolling never vibrates", was, view.lastHaptic)
  }

  @Test
  fun `all of the dock moves together`() {
    show()
    change(::fold)
    repeat(12) {
      frame()
      val t = (372 - seen("dock-tabs").width.value) / (372 - 56)
      val row = seen("dock-row")
      assertEquals(20 + 66 * t, row.left.value, 2.5f)
    }
  }

  @Test
  fun `a fold that is turned around goes on from where and how fast it was`() {
    show()
    change(::fold)
    val before = frames(8, ::bar)
    val speed = before[7] - before[6]
    assertTrue("$speed", speed < -5f)
    change(::unfold)
    val after = frames(60, ::bar)
    assertTrue("no jump: ${before.last()} ${after.take(3)}", abs(after[0] - before.last()) < abs(speed) * 2.5f)
    assertTrue("it first goes on: ${after.take(5)}", after.min() < before.last())
    assertEquals(372f, after.last(), 1f)
  }

  @Test
  fun `reduced, the dock is folded in a frame`() {
    show(reduced = true)
    change(::fold)
    frames(2) { 0f }
    assertEquals(56f, bar(), .5f)
    change(::unfold)
    frames(2) { 0f }
    assertEquals(372f, bar(), .5f)
  }

  @Test
  fun `the highlight slides to the tab`() {
    // Five places with Search, so that Spaces is two places away and not at the end, where the bar stops the spring.
    stage.hasSearch = true
    show()
    val from = seen("dock-highlight").left.value
    compose.onNodeWithTag("tab:Spaces").performClick()
    val lefts = frames(70) { seen("dock-highlight").left.value }
    assertTrue("$lefts", lefts.any { it in (from + 40)..(from + 110) })
    // Two places on: 352 / 5 each.
    assertEquals(from + 140.8f, lefts.last(), 1.5f)
    assertTrue("springy", lefts.max() > from + 142.8f)
    // At the end of the bar the spring meets its edge instead.
    compose.onNodeWithTag("tab:Photos").performClick()
    val back = frames(70) { seen("dock-highlight").left.value }
    assertTrue("never past the bar: ${back.min()}", back.min() >= from - .01f)
  }

  // Held and slid, as iOS's tab bar. Three places, 352 / 3 wide from 10 in: their middles are 68.7, 186 and 303.3 into the bar.

  private fun highlightMiddle() = seen("dock-highlight").let { (it.left.value + it.right.value) / 2 } - seen("dock-tabs").left.value

  private fun touch(block: TouchInjectionScope.() -> Unit) {
    compose.onNodeWithTag("dock-tabs", useUnmergedTree = true).performTouchInput(block)
    frame()
  }

  @Test
  fun `a finger held on a tab takes the highlight there at once, and the tab is chosen when it lets go`() {
    stage.bar = SpacesOnly
    show()
    touch { down(Offset(303f, 32f)) }
    frames(70) { 0f }
    assertEquals("under the finger before it lets go", 303.3f, highlightMiddle(), 1.5f)
    tab(Tab.Photos).assertIsSelected()
    touch { up() }
    frames(70) { 0f }
    tab(Tab.Library).assertIsSelected()
    assertEquals(303.3f, highlightMiddle(), 1.5f)
  }

  @Test
  fun `slid along the tabs, the highlight follows the finger and ticks at each tab, and letting go chooses the tab under it`() {
    stage.bar = SpacesOnly
    show()
    val was = view.lastHaptic
    touch { down(Offset(68f, 32f)) }
    for (x in listOf(90f, 120f, 150f, 180f, 210f, 240f)) {
      touch { moveTo(Offset(x, 32f)) }
      frames(2) { 0f }
    }
    frames(60) { 0f }
    assertEquals("it rests under the finger, between two tabs too", 240f, highlightMiddle(), 2f)
    assertEquals("a tick for each tab it reaches", Haptic.Tick.constant(), view.lastHaptic)
    assertTrue(was != view.lastHaptic)
    tab(Tab.Photos).assertIsSelected()
    touch { moveTo(Offset(290f, 32f)) }
    touch { up() }
    frames(70) { 0f }
    tab(Tab.Library).assertIsSelected()
    assertEquals("and settles in its middle", 303.3f, highlightMiddle(), 1.5f)
  }

  @Test
  fun `slid past the last tab, the highlight stops at it`() {
    stage.bar = SpacesOnly
    show()
    touch { down(Offset(68f, 32f)) }
    for (x in listOf(120f, 200f, 280f, 360f, 371f)) touch { moveTo(Offset(x, 32f)) }
    frames(60) { 0f }
    assertEquals(303.3f, highlightMiddle(), 1.5f)
    touch { up() }
  }

  @Test
  fun `slid onto Search, the highlight goes there too, and letting go opens search`() {
    stage.hasSearch = true
    show()
    // Five places with Search, 352 / 5 wide from 10 in: Search's middle is 326.8 into the bar. The finger goes past it, to the
    // bar's end, and the highlight stays on Search.
    touch { down(Offset(45f, 32f)) }
    for (x in listOf(100f, 160f, 220f, 280f, 330f, 370f)) touch { moveTo(Offset(x, 32f)) }
    frames(60) { 0f }
    assertEquals("on Search", 326.8f, highlightMiddle(), 1.5f)
    touch { up() }
    frames(5) { 0f }
    assertTrue(stage.navigation.searching)
  }

  @Test
  fun `let go far above the bar, the slide chooses nothing and the highlight goes back`() {
    stage.bar = SpacesOnly
    show()
    touch { down(Offset(68f, 32f)) }
    for (x in listOf(120f, 200f, 300f)) touch { moveTo(Offset(x, 32f)) }
    touch { moveTo(Offset(300f, -120f)) }
    touch { up() }
    frames(70) { 0f }
    tab(Tab.Photos).assertIsSelected()
    tab(Tab.Library).assertIsNotSelected()
    assertEquals(68.7f, highlightMiddle(), 1.5f)
  }

  @Test
  fun `a slide is not also a tap on the tab it started on`() {
    stage.bar = SpacesOnly
    show()
    touch { down(Offset(186f, 32f)) }
    for (x in listOf(210f, 250f, 290f)) touch { moveTo(Offset(x, 32f)) }
    touch { up() }
    frames(70) { 0f }
    tab(Tab.Library).assertIsSelected()
    tab(Tab.Spaces).assertIsNotSelected()
  }

  @Test
  fun `the dock leaves for a selection and comes back, also in the middle`() {
    show()
    val rest = seen("dock-tabs").top.value
    change { stage.selecting = true }
    val out = frames(6) { seen("dock-tabs").top.value }
    assertTrue("$rest $out", out.last() > rest + 5)
    change { stage.selecting = false }
    val back = frames(80) { seen("dock-tabs").top.value }
    assertTrue("from where it was: $out $back", abs(back[0] - out.last()) < 70)
    assertTrue("with the speed it had: $back", back.max() > out.last())
    assertEquals(rest, back.last(), 1f)
  }

  // Tabs

  @Test
  fun `a tab fades in over the last one and grows to its size`() {
    show()
    compose.onNodeWithTag("tab:Library").performClick()
    val widths = frames(5) { seen("list:Library").width.value }
    assertTrue("$widths", widths.any { it in 405.5f..411.9f })
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    frames(40) { 0f }
    assertEquals(412f, seen("list:Library").width.value, .5f)
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
  }

  @Test
  fun `going back to a tab that is still under it ends where it should`() {
    show()
    compose.onNodeWithTag("tab:Library").performClick()
    frames(6) { 0f }
    compose.onNodeWithTag("tab:Photos").performClick()
    frames(60) { 0f }
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    compose.onNodeWithTag("list:Library").assertIsNotDisplayed()
  }

  @Test
  fun `reduced, a tab only fades, and quickly`() {
    show(reduced = true)
    compose.onNodeWithTag("tab:Library").performClick()
    val widths = frames(15) { seen("list:Library").width.value }
    assertTrue("$widths", widths.all { it > 411.5f })
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
  }

  // Pages

  private fun left(route: Route) = seen("page:$route").left.value

  @Test
  fun `a page comes in from its end and rests without overshoot`() {
    show()
    change { stage.navigation = stage.navigation.push(Route.Logs) }
    val lefts = frames(60) { left(Route.Logs) }
    assertTrue("$lefts", lefts.any { it in 5f..45f })
    assertEquals(0f, lefts.last(), .5f)
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
  }

  @Test
  fun `a page that is left on its way in turns around where it is`() {
    show()
    change { stage.navigation = stage.navigation.push(Route.Logs) }
    val inward = frames(6) { left(Route.Logs) }
    assertTrue("$inward", inward.last() in 3f..48f)
    change { stage.navigation = stage.navigation.back()!! }
    val next = left(Route.Logs)
    assertTrue("$inward $next", abs(next - inward.last()) < 12f)
    frames(60) { 0f }
    compose.onAllNodesWithTag("page:Logs").fetchSemanticsNodes().let { assertEquals(0, it.size) }
  }

  @Test
  fun `reduced, a page fades in its place`() {
    show(reduced = true)
    change { stage.navigation = stage.navigation.push(Route.Logs) }
    assertTrue(frames(15) { left(Route.Logs) }.all { it == 0f })
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
    change { stage.navigation = stage.navigation.back()!! }
    compose.onNodeWithTag("page:Logs").assertIsDisplayed()
    frames(15) { 0f }
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    assertEquals(0, compose.onAllNodesWithTag("page:Logs").fetchSemanticsNodes().size)
  }

  private fun gesture(progress: Float) = compose.runOnUiThread {
    val dispatcher = compose.activity.onBackPressedDispatcher
    dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
    dispatcher.dispatchOnBackProgressed(BackEventCompat(100f, 400f, progress, BackEventCompat.EDGE_LEFT))
  }

  @Test
  fun `back follows the platform's curve, and a gesture let go springs back`() {
    show()
    change { stage.navigation = stage.navigation.push(Route.Logs) }
    frames(60) { 0f }
    gesture(.1f)
    frame()
    val early = 412 - seen("page:Logs").width.value
    assertTrue("more than a tenth of the way: $early", early > 41.2f * .1f * 2)
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
    val widths = frames(60) { seen("page:Logs").width.value }
    assertTrue("$widths", widths[0] < 411.9f)
    assertEquals(412f, widths.last(), .5f)
  }

  @Test
  fun `the finger is followed also when motion is reduced`() {
    show(reduced = true)
    change { stage.navigation = stage.navigation.push(Route.Logs) }
    frames(20) { 0f }
    gesture(.5f)
    frame()
    assertTrue(seen("page:Logs").width.value < 400f)
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
    frame()
    frame()
    assertEquals(412f, seen("page:Logs").width.value, .5f)
  }

  // Start

  @Test
  fun `the shell settles once when the app starts, and not when it comes back`() {
    compose.mainClock.autoAdvance = false
    val restoration = StateRestorationTester(compose)
    restoration.setContent { Window(onView = { view = it }) { stage.Show() } }
    frame()
    val lefts = frames(40) { seen("dock-tabs").width.value }
    assertTrue("$lefts", lefts.first() > 374f)
    assertEquals(372f, lefts.last(), .5f)
    compose.mainClock.autoAdvance = true
    restoration.emulateSavedInstanceStateRestore()
    compose.mainClock.autoAdvance = false
    assertEquals(372f, frames(2) { seen("dock-tabs").width.value }.first(), .5f)
  }

  @Test
  fun `everything is where it was after the process has died`() {
    val restoration = StateRestorationTester(compose)
    stage.navigation = Navigation(Tab.Library).push(Route.Settings).push(Route.Logs)
    restoration.setContent { Window { stage.Show() } }
    restoration.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("page:Logs").assertIsDisplayed()
    assertEquals("at once", 0f, left(Route.Logs), 0f)
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
    compose.onNodeWithTag("list:Library").assertIsDisplayed()
  }
}
