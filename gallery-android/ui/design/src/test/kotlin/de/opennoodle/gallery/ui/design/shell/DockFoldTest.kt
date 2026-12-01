package de.opennoodle.gallery.ui.design.shell

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `gallery_dock_test.dart`, scroll folding. */
@RunWith(AndroidJUnit4::class)
class DockFoldTest {
  @get:Rule val compose = createComposeRule()

  private fun fold(density: Float = 1f) = DockFold(density)

  @Test
  fun `more than 24 dp down folds, more than 24 dp up unfolds`() {
    for (density in listOf(1f, 2.6f)) {
      val fold = fold(density)
      fold.scrolled(24 * density, 500 * density)
      assertFalse(fold.folded)
      fold.scrolled(.5f, 501 * density)
      assertTrue(fold.folded)
      fold.scrolled(-24 * density, 477 * density)
      assertTrue(fold.folded)
      fold.scrolled(-.5f, 476 * density)
      assertFalse(fold.folded)
    }
  }

  @Test
  fun `travel counts in one direction`() {
    val fold = fold()
    repeat(50) {
      fold.scrolled(20f, 500f)
      fold.scrolled(-20f, 480f)
    }
    assertFalse("a jittery finger", fold.folded)
    repeat(5) { fold.scrolled(5f, 500f) }
    assertTrue("a slow one", fold.folded)
  }

  @Test
  fun `within 30 dp of the top it is always unfolded`() {
    val fold = fold()
    fold.scrolled(100f, 100f)
    assertTrue(fold.folded)
    fold.scrolled(-1f, 30f)
    assertTrue(fold.folded)
    fold.scrolled(-1f, 29.9f)
    assertFalse(fold.folded)
    fold.scrolled(29f, 29f)
    fold.scrolled(20f, 40f)
    assertFalse("travel near the top does not count", fold.folded)
  }

  @Test
  fun `springing back at the end is not asking for the dock`() {
    val fold = fold()
    fold.scrolled(100f, 900f)
    fold.scrolled(-100f, 900f, atEnd = true)
    assertTrue(fold.folded)
  }

  @Test
  fun `another tab unfolds and starts over`() {
    val fold = fold()
    fold.scrolled(100f, 900f)
    fold.unfold()
    assertFalse(fold.folded)
    fold.scrolled(24f, 900f)
    assertFalse(fold.folded)
  }

  private var list by mutableIntStateOf(0)
  private lateinit var fold: DockFold
  private var long by mutableStateOf(true)

  private fun show() = compose.setContent {
    fold = remember { DockFold(1f) }
    key(list) {
      val state = rememberLazyListState()
      LazyColumn(Modifier.fillMaxSize().testTag("list").foldsDock(fold, state), state) {
        item {
          Row(Modifier.testTag("row").horizontalScroll(rememberScrollState())) { repeat(30) { Spacer(Modifier.size(100.dp, 120.dp)) } }
        }
        items(if (long) 100 else 1) { Column { Spacer(Modifier.height(80.dp)) } }
      }
    }
  }

  private fun drag(by: Float, on: String = "list") =
    compose.onNodeWithTag(on).performTouchInput { swipe(center, center + Offset(0f, by), 400) }

  @Test
  fun `scrolling a list folds and unfolds`() {
    show()
    drag(-200f)
    compose.runOnIdle { assertTrue(fold.folded) }
    drag(60f)
    compose.runOnIdle { assertFalse(fold.folded) }
  }

  @Test
  fun `a row of its own never folds`() {
    show()
    compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
    compose.runOnIdle { assertFalse(fold.folded) }
  }

  @Test
  fun `pulling down at the top unfolds, though nothing scrolls`() {
    show()
    drag(-200f)
    compose.runOnIdle { assertTrue(fold.folded) }
    compose.runOnIdle { fold.scrolled(-1000f, 2000f); fold.scrolled(100f, 2000f) }
    drag(2000f)
    drag(200f)
    compose.runOnIdle { assertFalse(fold.folded) }
  }

  @Test
  fun `content swapped for a list at its top unfolds`() {
    show()
    drag(-200f)
    compose.runOnIdle { assertTrue(fold.folded) }
    list++
    compose.runOnIdle { assertFalse(fold.folded) }
  }

  @Test
  fun `a list too short to scroll never folds`() {
    long = false
    show()
    drag(-200f)
    compose.runOnIdle { assertEquals(false, fold.folded) }
  }
}
