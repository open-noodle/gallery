package de.opennoodle.gallery.ui.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The grid on a page: its place, the list, and what is pinned above its first photo. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h900dp-mdpi")
class TimelineTest {
  @get:Rule val compose = createComposeRule()
  private val stage = TimelineStage()
  private val view get() = stage.state.view!!

  private fun lane() {
    stage.lane = {
      Row(Modifier.fillMaxWidth().height(120.dp).testTag("lane").horizontalScroll(scroll())) {
        repeat(10) { Box(Modifier.size(100.dp).testTag("card$it").clickable { tapped += it }) }
      }
    }
  }

  private val tapped = ArrayList<Int>()
  private var offset by mutableStateOf(0)

  @androidx.compose.runtime.Composable
  private fun scroll(): androidx.compose.foundation.ScrollState = rememberScrollState().also { SideEffect { offset = it.value } }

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
    compose.onNodeWithTag("lane").performTouchInput { swipe(center, center + Offset(-200f, 0f), 200) }
    compose.waitForIdle()
    assertEquals(0.0, view.model.scroll, 0.0)
    assertTrue("$offset", offset > 50)
    compose.onNodeWithTag("lane").performTouchInput { swipe(center, center + Offset(0f, -300f), 300) }
    compose.waitForIdle()
    assertTrue(view.model.scroll > 100)
    assertTrue("a drag is no tap", tapped.isEmpty())
  }

  @Test fun `two fingers on the lane zoom the grid`() {
    stage.snapshot = photos(5000)
    lane()
    compose.setContent { stage.Show() }
    compose.waitForIdle()
    compose.onNodeWithTag("lane").performTouchInput {
      down(0, Offset(100f, 20f))
      down(1, Offset(360f, 100f))
      for (k in 1..12) {
        updatePointerTo(0, Offset(100f + k * 8, 20f))
        updatePointerTo(1, Offset(360f - k * 8, 100f))
        move(16)
      }
      up(1)
      up(0)
    }
    compose.waitForIdle()
    assertEquals(3, view.model.settled)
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
    val first = told
    assertNotNull(first)
    compose.runOnIdle { view.jumpTo(2500) }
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
