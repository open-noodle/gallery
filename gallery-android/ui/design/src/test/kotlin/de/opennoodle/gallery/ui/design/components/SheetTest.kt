package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.Host
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

private const val STATUS_BAR = 40
private const val WINDOW = 800
private const val HANDLE = 48f

/** One pixel is one dp: the numbers below are both. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h${WINDOW}dp-mdpi")
class SheetTest {
  @get:Rule val compose = createComposeRule()

  private var open by mutableStateOf(true)
  private var dismissals = 0

  /** Stays where it is while the sheet moves in it. */
  private val window get() = compose.onNode(isDialog())
  private val body get() = compose.onNodeWithTag("body")
  private val SemanticsNodeInteraction.top get() = getUnclippedBoundsInRoot().top.value

  @OptIn(ExperimentalMaterial3Api::class)
  private fun show(height: Int) {
    compose.setContent {
      Host {
        if (open) {
          Sheet(null, { dismissals++; open = false }, Modifier.testTag("sheet"), rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.testTag("body").verticalScroll(rememberScrollState())) { Box(Modifier.fillMaxWidth().height(height.dp)) }
          }
        }
      }
    }
    compose.waitForIdle()
    // A sheet is a window of its own: the status bar over it is told to that window.
    compose.runOnIdle {
      val bar = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, STATUS_BAR, 0, 0)).build()
      ShadowDialog.getLatestDialog().window!!.decorView.dispatchApplyWindowInsets(bar.toWindowInsets()!!)
    }
    compose.waitForIdle()
  }

  /** Pulls down from [from], a little at a time; the content's place after each step. */
  private fun drag(from: Offset): List<Float> {
    window.performTouchInput { down(from) }
    return List(30) { step ->
      window.performTouchInput { moveTo(from + Offset(0f, (step + 1) * 10f)) }
      compose.waitForIdle()
      body.top
    }
  }

  private fun assertFollows(content: Int, from: (body: Float) -> Float) {
    show(content)
    val places = drag(Offset(200f, from(body.top)))
    // The first steps are the slop. Of single touches in a test a moving sheet takes every other one: two steps are looked at together.
    assertTrue("it does not follow the finger: $places", places.drop(3).windowed(3).all { (a, b, c) -> b >= a && c >= b && c - a >= 9f })
    window.performTouchInput { up() }
    compose.waitForIdle()
    assertEquals("dismissed", 1, dismissals)
    compose.onAllNodesWithTag("sheet").assertCountEquals(0)
  }

  // Given a sheet that reaches under the status bar and only just fits (#1711), when it is pulled down, then it follows the
  // finger and goes.
  @Test
  fun `a sheet as high as the window follows a finger on its content, and goes`() = assertFollows(715) { it + 50 }

  @Test
  fun `a sheet as high as the window follows a finger on its handle, and goes`() = assertFollows(715) { it - 24 }

  @Test
  fun `a sheet higher than the window follows a finger, and goes`() = assertFollows(2000) { it + 50 }

  @Test
  fun `a low sheet follows a finger, and goes`() = assertFollows(400) { it + 20 }

  @Test
  fun `however high it is, its content stays clear of the status bar`() {
    show(2000)
    assertEquals("under the status bar and the handle", STATUS_BAR + HANDLE, body.top, 1f)
    assertEquals("to the bottom", WINDOW - 16f, body.getUnclippedBoundsInRoot().bottom.value, 1f)
  }
}
