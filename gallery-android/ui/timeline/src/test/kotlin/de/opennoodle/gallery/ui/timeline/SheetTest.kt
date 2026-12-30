package de.opennoodle.gallery.ui.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.BottomSheetScaffoldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.timeline.overview.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A list of photos in a sheet, as below the map: a drag on them opens the sheet, scrolls them once it is open, and closes it from their top. */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h900dp-mdpi")
class SheetTest {
  @get:Rule val compose = createComposeRule()
  private lateinit var sheet: BottomSheetScaffoldState
  private val opened = ArrayList<Int>()

  private fun show(content: @Composable () -> Unit) {
    compose.setContent {
      sheet = rememberBottomSheetScaffoldState()
      BottomSheetScaffold(
        sheetContent = {
          Box(Modifier.fillMaxWidth().height(SHEET.dp)) { CompositionLocalProvider(LocalGridInSheet provides true, content = content) }
        },
        scaffoldState = sheet, sheetPeekHeight = 300.dp, sheetDragHandle = null,
      ) {}
    }
    compose.waitForIdle()
  }

  private val value get() = sheet.bottomSheetState.currentValue

  /** The finger rests before it leaves, unless something is [thrown]. */
  private fun drag(from: Float, to: Float, thrown: Boolean = false) {
    press(from)
    move(from, to)
    compose.onRoot().performTouchInput {
      if (!thrown) repeat(10) { moveTo(Offset(200f, to), 16) }
      up()
    }
    compose.waitForIdle()
  }

  private fun press(y: Float) = compose.onRoot().performTouchInput { down(Offset(200f, y)) }

  /** A frame between any two steps, in which the sheet moves and the photos with it. */
  private fun move(from: Float, to: Float, steps: Int = 20) = repeat(steps) { k ->
    compose.onRoot().performTouchInput { moveTo(Offset(200f, from + (to - from) * (k + 1) / steps), 16) }
    compose.waitForIdle()
  }

  private fun assertPullsAndScrolls(isResting: () -> Boolean, scroll: () -> Double) {
    assertEquals(SheetValue.PartiallyExpanded, value)
    val top = { sheet.bottomSheetState.requireOffset() }
    val peek = top()
    // The sheet stays under the finger, though the photos move with it.
    press(800f)
    move(800f, 600f, steps = 70)
    assertEquals("under the finger", peek - 200, top(), 30f)
    assertEquals("not scrolled meanwhile", 0.0, scroll(), 2.0)
    compose.onRoot().performTouchInput { up() }
    compose.waitForIdle()
    assertEquals(SheetValue.Expanded, value)
    drag(700f, 400f)
    assertEquals(SheetValue.Expanded, value)
    assertEquals("the photos scroll", 300.0, scroll(), 30.0)
    drag(400f, 500f)
    assertEquals("back within them", 200.0, scroll(), 40.0)
    assertEquals(SheetValue.Expanded, value)
    // Up to their top and on: the sheet follows, and shuts.
    drag(300f, 880f)
    assertEquals(0.0, scroll(), 1.0)
    assertEquals(SheetValue.PartiallyExpanded, value)
    // Thrown open, only the sheet flies.
    drag(800f, 650f, thrown = true)
    assertEquals(SheetValue.Expanded, value)
    assertTrue("the photos do not fly too", isResting())
    assertEquals(0.0, scroll(), 2.0)
  }

  private val stage = TimelineStage()

  private fun grid() {
    stage.snapshot = photos(5000)
    stage.room = GridRoom()
    stage.options = TimelineOptions(level = 1, isSelectable = false)
    stage.listener = object : GridListener { override fun onOpen(position: Int) { opened += position } }
    show { stage.Show(DpSize(411.dp, SHEET.dp)) }
  }

  @Test fun `the grid`() {
    grid()
    assertPullsAndScrolls({ stage.state.view!!.isResting }) { stage.state.view!!.model.scroll }
  }

  @Test fun `Months`() {
    val months = Stage(photos(20_000)).apply { size = DpSize(411.dp, SHEET.dp) }
    show { months.Show() }
    compose.runOnIdle { months.state.choose(Grouping.Months) }
    compose.waitForIdle()
    assertPullsAndScrolls({ months.state.months!!.isResting }) { months.state.offsetOf(Grouping.Months).toDouble() }
  }

  @Test fun `two fingers change the density and leave the sheet, one opens a photo`() {
    grid()
    compose.onRoot().performTouchInput {
      down(Offset(200f, 700f))
      up()
    }
    compose.waitForIdle()
    assertEquals(1, opened.size)
    compose.onRoot().performTouchInput {
      down(0, Offset(200f, 700f))
      down(1, Offset(200f, 760f))
      for (k in 1..20) {
        updatePointerTo(0, Offset(200f, 700f - 4 * k))
        updatePointerTo(1, Offset(200f, 760f + 4 * k))
        move(16)
      }
      up(0)
      up(1)
    }
    compose.waitForIdle()
    assertEquals(SheetValue.PartiallyExpanded, value)
    assertEquals(0, stage.state.view!!.model.nearest())
  }

  private companion object {
    const val SHEET = 700
  }
}
