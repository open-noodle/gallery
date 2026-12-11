package de.opennoodle.gallery.ui.timeline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import java.util.concurrent.TimeUnit
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.api.TimelineAnchor
import org.junit.Assert.assertEquals
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The grid on a page: its place, the list, and what is pinned above its first photo. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h900dp-mdpi")
class TimelineTest {
  @get:Rule val compose = createComposeRule()
  private val stage = TimelineStage()
  private val view get() = stage.state.view!!

  private fun lane(height: Int = 120) {
    stage.lane = {
      Row(Modifier.fillMaxWidth().height(height.dp).testTag("lane").horizontalScroll(sideways)) {
        repeat(10) { Box(Modifier.size(100.dp).testTag("card$it").clickable { tapped += it }) }
      }
    }
  }

  /** Nothing is drawn here by itself. */
  private fun frames(count: Int = 60) {
    val canvas = Canvas(Bitmap.createBitmap(500, 1000, Bitmap.Config.ARGB_8888))
    repeat(count) {
      compose.runOnUiThread {
        view.computeScroll()
        view.draw(canvas)
      }
      shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
    }
    compose.waitForIdle()
  }

  private val tapped = ArrayList<Int>()
  private val sideways = ScrollState(0)

  @Test fun `the header can read whether photos are under its title, whether the grid is at its very top and whether dates are on the photos`() {
    stage.snapshot = photos(20_000)
    stage.options = TimelineOptions(level = 2)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    frames(3)
    assertTrue(stage.state.isAtTop)
    assertFalse(stage.state.photosUnderTitle)
    assertTrue((stage.state.level ?: Levels.START) < Levels.PAGED)
    // One pixel is not yet under it, and nearly at the top is at the top (iOS: within 24 points).
    compose.runOnUiThread { view.moveBy(1.0) }
    frames(2)
    assertTrue(stage.state.isAtTop)
    assertFalse(stage.state.photosUnderTitle)
    compose.runOnUiThread { view.moveBy(23.0) }
    frames(2)
    assertFalse(stage.state.isAtTop)
    compose.runOnUiThread { view.moveBy(400.0) }
    frames(2)
    assertTrue(stage.state.photosUnderTitle)
    compose.runOnIdle { stage.state.snapTo(Levels.PAGED) }
    frames(2)
    assertEquals(Levels.PAGED, stage.state.level)
    compose.runOnIdle { stage.state.scrollToTop() }
    frames(80)
    assertTrue(stage.state.isAtTop)
    assertFalse(stage.state.photosUnderTitle)
  }

  @Test fun `it starts at the density it is told, until somebody chose one`() {
    stage.snapshot = photos(2000)
    stage.options = TimelineOptions(level = 1)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertEquals(1, stage.state.level)
    stage.options = TimelineOptions(level = 3)
    compose.waitForIdle()
    assertEquals("a grid that is open stays as it is", 1, stage.state.level)
  }

  /**
   * A grid opens at the density last settled on in any grid while the app runs, before the one kept in the settings (iOS
   * `openingDensity`, owner 2026-12-06: albums and spaces opened far out after Photos had been zoomed in).
   */
  @Test fun `a grid opens at the density last settled on in any grid`() {
    OpeningLevel.forget()
    assertEquals("nothing settled yet: the kept one", 1, OpeningLevel.of(kept = 1))
    stage.snapshot = photos(5000)
    stage.options = TimelineOptions(level = 2)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertEquals("opening where it was told settles nothing", 1, OpeningLevel.of(kept = 1))
    compose.runOnIdle { view.zoomTo(4) }
    frames()
    assertEquals(4, view.model.settled)
    assertEquals("the density just settled on, not the kept one", 4, OpeningLevel.of(kept = 1))
    compose.runOnIdle { view.zoomTo(1) }
    frames()
    assertEquals("zooming back in counts too", 1, OpeningLevel.of(kept = 4))
    OpeningLevel.forget()
  }

  /**
   * A set that fits on one screen at the densest level with days opens there, not under month chips that would cover its few photos
   * (owner, 2026-12-06). Nothing is settled by it: the next grid opens where it would have.
   */
  @Test fun `a set that fits on a screen opens at a day level instead of under month chips`() {
    OpeningLevel.forget()
    val levels = ArrayList<Int>()
    stage.listener = object : GridListener { override fun onLevel(level: Int) { levels += level } }
    stage.snapshot = photos(1)
    stage.options = TimelineOptions(level = 3)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertEquals(Levels.START, view.model.settled)
    assertEquals(Levels.START, stage.state.level)
    assertTrue((stage.state.level ?: Levels.START) < Levels.PAGED)
    assertEquals(emptyList<Int>(), levels)
    assertEquals("nothing settled: the kept one", 3, OpeningLevel.of(kept = 3))
    // Zoomed out by the user, it stays there, also when the list changes.
    compose.runOnIdle { view.zoomTo(3) }
    frames()
    stage.snapshot = photos(2)
    compose.waitForIdle()
    assertEquals(3, view.model.settled)
    OpeningLevel.forget()
  }

  @Test fun `a set larger than a screen at that level opens at the level it is told`() {
    stage.snapshot = photos(2000)
    stage.options = TimelineOptions(level = 3)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertEquals(3, view.model.settled)
  }

  @Test fun `a small set that comes after the grid was laid out opens at a day level too`() {
    stage.options = TimelineOptions(level = 4)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    stage.snapshot = photos(3)
    compose.waitForIdle()
    assertEquals(Levels.START, view.model.settled)
    assertEquals(Levels.START, stage.state.level)
  }

  @Test fun `a small set told to open nearer stays there`() {
    stage.snapshot = photos(3)
    stage.options = TimelineOptions(level = 1)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertEquals(1, view.model.settled)
  }

  /**
   * Day headings turned on where days have none (months and years are chips) take the grid to the nearest level that has them, so
   * that the switch shows what it did (owner, 2026-12-06).
   */
  @Test fun `turning day headings on at a month level zooms in to the nearest level with them`() {
    val levels = ArrayList<Int>()
    stage.listener = object : GridListener { override fun onLevel(level: Int) { levels += level } }
    stage.snapshot = photos(2000)
    stage.options = TimelineOptions(level = 3)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertEquals(3, view.model.settled)
    stage.options = TimelineOptions(level = 3, style = GridStyle(dayHeadings = true))
    compose.waitForIdle()
    frames()
    assertEquals(Levels.START, view.model.settled)
    assertEquals(Levels.START, stage.state.level)
    assertEquals(Arrangement.Headings, view.model.arrangement(view.model.settled))
    assertEquals("as any zoom, it is the level kept", listOf(Levels.START), levels)
    // Turned off, it stays where it is.
    stage.options = TimelineOptions(level = 3)
    compose.waitForIdle()
    frames()
    assertEquals(Levels.START, view.model.settled)
  }

  @Test fun `a grid opened with day headings on stays at the level it is told, and one turned on at a day level stays too`() {
    stage.snapshot = photos(2000)
    stage.options = TimelineOptions(level = 4, style = GridStyle(dayHeadings = true))
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    frames()
    assertEquals(4, view.model.settled)
    compose.runOnIdle { view.zoomTo(1) }
    frames()
    stage.options = TimelineOptions(level = 4)
    compose.waitForIdle()
    stage.options = TimelineOptions(level = 4, style = GridStyle(dayHeadings = true))
    compose.waitForIdle()
    frames()
    assertEquals(1, view.model.settled)
  }

  @Test fun `place and density survive the process`() {
    stage.snapshot = photos(5000)
    val tester = StateRestorationTester(compose)
    tester.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle {
      view.snapTo(3)
      stage.state.level = 3
      view.jumpTo(2500)
    }
    compose.waitForIdle()
    val row = view.model.snapshot!!.key(2500)
    val y = view.rectOf(row)!!.top
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertEquals(3, view.model.settled)
    assertEquals(y, view.rectOf(row)!!.top, 2f)
  }

  @Test fun `place and density survive while the index is built again`() {
    val list = photos(5000)
    stage.snapshot = list
    val tester = StateRestorationTester(compose)
    tester.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { view.jumpTo(2500) }
    compose.waitForIdle()
    val y = view.rectOf(list.key(2500))!!.top
    stage.snapshot = null
    compose.waitForIdle()
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertTrue(view.isLoading)
    stage.snapshot = photos(5000)
    compose.waitForIdle()
    assertNotNull("it went to the top", view.rectOf(list.key(2500)))
    assertEquals(y, view.rectOf(list.key(2500))!!.top, 2f)
  }

  @Test fun `text of another size makes the grid anew where it was`() {
    stage.snapshot = photos(5000)
    var fontScale by mutableStateOf(1f)
    compose.setContent { stage.Show(fontScale = fontScale) }
    compose.waitForIdle()
    compose.runOnIdle { view.jumpTo(2500) }
    compose.waitForIdle()
    val was = view
    val y = view.rectOf(was.model.snapshot!!.key(2500))!!.top
    fontScale = 2f
    compose.waitForIdle()
    assertTrue(view !== was)
    assertNotNull("it went to the top", view.rectOf(was.model.snapshot!!.key(2500)))
    assertEquals(y, view.rectOf(was.model.snapshot!!.key(2500))!!.top, 2f)
  }

  @Test fun `a grid that went and comes again is where it was`() {
    stage.snapshot = photos(5000)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { view.jumpTo(2500) }
    compose.waitForIdle()
    val row = view.model.snapshot!!.key(2500)
    val y = view.rectOf(row)!!.top
    stage.isShown = false
    compose.waitForIdle()
    stage.isShown = true
    compose.waitForIdle()
    assertEquals(y, view.rectOf(row)?.top ?: -1f, 2f)
  }

  @Test fun `Years and Months ask where it is and put it somewhere`() {
    val list = photos(5000)
    stage.snapshot = list
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { stage.state.show(list.key(2500), list.days[2500]) }
    compose.waitForIdle()
    assertEquals(list.key(2500), stage.state.position()!!.row)
    assertTrue(view.rectOf(list.key(2500))!!.top >= 0)
    compose.runOnIdle { stage.state.show(RowKey(9, 9), list.days[1200]) }
    compose.waitForIdle()
    assertEquals("a photo that is gone is found by its day", list.days[1200], stage.state.position()!!.day)
  }

  @Test fun `a search's few results shown in the grid's place, and taken away again, leave the photos where they stood`() {
    val list = photos(5000)
    stage.snapshot = list
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { stage.state.show(list.key(2500), list.days[2500]) }
    compose.waitForIdle()
    // Part of a row further, as a thumb leaves it.
    compose.runOnIdle { view.model.scrollTo(view.model.scroll + 37.0); view.invalidate() }
    compose.waitForIdle()
    val stood = stage.state.standing()!!
    val top = view.rectOf(stood.row)!!.top
    // The search's answer, other photos than the page's, put at their top.
    val results = snapshotOf(longArrayOf(90_001, 90_002, 90_003)) { list.days[0] }
    compose.runOnIdle { stage.state.showNext(results.key(0), results.days[0]) }
    stage.snapshot = results
    compose.waitForIdle()
    assertEquals(results.key(0), stage.state.position()!!.row)
    // The search ends: the page's photos, where they were.
    compose.runOnIdle { stage.state.showNext(stood) }
    stage.snapshot = list
    compose.waitForIdle()
    assertEquals(stood.row, stage.state.standing()!!.row)
    assertEquals("to the pixel", top, view.rectOf(stood.row)!!.top, 1f)
  }

  @Test fun `put somewhere before there are photos it goes there when they come`() {
    val list = photos(5000)
    val tester = StateRestorationTester(compose)
    tester.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { stage.state.show(list.key(2500), list.days[2500]) }
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    stage.snapshot = list
    compose.waitForIdle()
    assertEquals(list.key(2500), stage.state.position()!!.row)
  }

  @Test fun `put somewhere while the list came but has no room yet, it goes there`() {
    val list = photos(5000)
    val grid = TimelineView(ApplicationProvider.getApplicationContext())
    grid.submit(list)
    assertTrue(grid.land(TimelineAnchor(list.key(2500), list.days[2500], GridModel.UNDER_HEADER)))
    grid.layout(0, 0, 1080, 2000)
    assertEquals(2500, grid.model.topPosition())
    assertFalse(grid.land(TimelineAnchor(list.key(1), list.days[1], 0)))
  }

  @Test fun `another list starts at the top`() {
    stage.snapshot = photos(5000)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { view.jumpTo(2500) }
    stage.list = "spaces"
    stage.snapshot = photos(4000, seed = 8)
    compose.waitForIdle()
    assertEquals(0.0, view.model.scroll, 0.0)
  }

  @Test fun `what is above the photos has its room, rides on them and goes with them`() {
    stage.snapshot = photos(5000)
    lane()
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertEquals(24f + 72 + 120, view.model.headEnd, 1f)
    compose.onNodeWithTag("lane").assertIsDisplayed()
    compose.onNodeWithTag("card1").performClick()
    assertEquals(listOf(1), tapped)
    compose.runOnIdle { view.jumpTo(1000) }
    compose.waitForIdle()
    assertTrue(stage.state.edge < 0)
    stage.lane = null
    compose.waitForIdle()
    assertEquals(24f + 72, view.model.metrics.head + view.model.metrics.topInset, 1f)
  }

  @Test fun `a lane that comes while photos are read moves none of them`() {
    stage.snapshot = photos(5000)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.runOnIdle { view.jumpTo(1000) }
    val y = view.rectOf(1004)!!.top
    lane()
    compose.waitForIdle()
    assertEquals(y, view.rectOf(1004)!!.top, 2f)
  }

  @Test fun `up and down on the lane is the grid's, sideways its own`() {
    stage.snapshot = photos(5000)
    lane()
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.onNodeWithTag("grid").performTouchInput { swipe(Offset(300f, 150f), Offset(100f, 150f), 200) }
    compose.waitForIdle()
    assertEquals(0.0, view.model.scroll, 0.0)
    assertTrue("${sideways.value}", sideways.value > 50)
    compose.onNodeWithTag("grid").performTouchInput { swipe(Offset(200f, 190f), Offset(200f, 20f), 300) }
    compose.waitForIdle()
    assertTrue(view.model.scroll > 100)
    assertTrue("a drag is no tap", tapped.isEmpty())
  }

  @Test fun `the scrubber goes over the memories, drawn above them, and its handle is held there`() {
    stage.snapshot = photos(5000)
    // As tall as the memories are.
    lane(240)
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    frames(3)
    val laneBottom = compose.onNodeWithTag("lane").fetchSemanticsNode().boundsInRoot.bottom
    assertTrue("the track begins on the memories: ${view.scrubTop} < $laneBottom", view.scrubTop < laneBottom)
    // Above the memories in the stack: the last thing drawn.
    val host = view.parent as ViewGroup
    assertTrue(host.getChildAt(host.childCount - 1) is ScrubberLayer)
    // Taken to the newest end, its handle is on the memories, and it is held there, not by the memories.
    compose.runOnUiThread { view.moveBy(3000.0) }
    frames(3)
    val right = view.width - 8f
    compose.onNodeWithTag("grid").performTouchInput {
      down(Offset(right, view.scrubber.handleY))
      moveTo(Offset(right, 0f))
      up()
    }
    frames(10)
    assertEquals(0.0, view.model.scroll, 1.0)
    assertTrue("${view.scrubber.handleY} on the memories", view.scrubber.handleY < laneBottom)
    compose.onNodeWithTag("grid").performTouchInput {
      down(Offset(right, view.scrubber.handleY))
      moveTo(Offset(right, view.scrubber.handleY + 200f))
    }
    frames(3)
    assertTrue("the grid scrubs", view.model.scroll > 100)
    compose.onNodeWithTag("grid").performTouchInput { up() }
    assertEquals(0, sideways.value)
    assertTrue(tapped.isEmpty())
  }

  @Test fun `two fingers on the lane zoom the grid`() {
    stage.snapshot = photos(5000)
    lane()
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.onNodeWithTag("grid").performTouchInput {
      down(0, Offset(100f, 110f))
      down(1, Offset(360f, 190f))
      for (k in 1..12) {
        updatePointerTo(0, Offset(100f + k * 4.5f, 110f))
        updatePointerTo(1, Offset(360f - k * 4.5f, 190f))
        move(16)
      }
      up(1)
      up(0)
    }
    frames()
    assertEquals(4, view.model.settled)
    assertTrue(tapped.isEmpty())
  }

  @Test fun `the time on screen is there at once, rolls when it has held still, and goes with the photos`() {
    var told: TimeOnScreen? = null
    compose.setContent {
      stage.Show()
      CompositionLocalProvider(LocalStrings provides rememberStringsLoader().load(AppLocale.English)) {
        told = rememberTimeOnScreen(stage.state, stage.snapshot, false)
      }
    }
    compose.waitForIdle()
    assertNull(told)
    stage.snapshot = photos(5000)
    compose.waitForIdle()
    frames(3)
    val first = told
    assertNotNull(first)
    compose.runOnIdle { view.jumpTo(2500) }
    frames(3)
    compose.waitUntil(5_000) { told != first }
    assertTrue(told!!.order < first!!.order)
    stage.snapshot = null
    compose.waitForIdle()
    assertNull(told)
  }

  @Test fun `the first photos come in a wave, once`() {
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    assertTrue(view.isLoading)
    assertFalse(stage.state.wasSeen)
    stage.snapshot = photos(100)
    compose.waitForIdle()
    assertTrue(stage.state.wasSeen)
  }
}
