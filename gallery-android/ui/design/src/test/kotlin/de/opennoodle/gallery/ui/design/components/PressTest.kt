package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.Host
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `pressable_test.dart`. */
@RunWith(AndroidJUnit4::class)
class PressTest {
  @get:Rule val compose = createComposeRule()

  private val source = MutableInteractionSource()
  private var taps = 0

  private fun show(reduced: Boolean = false, scroller: Boolean = false) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      Host(reduced) {
        val box = @androidx.compose.runtime.Composable {
          Box(Modifier.testTag("touch").size(100.dp).clickable(source, null) { taps++ }.pressed(source, Press.Control)) {
            Box(Modifier.testTag("look").size(100.dp).background(Color.Red))
          }
        }
        if (scroller) Column(Modifier.size(100.dp, 200.dp).verticalScroll(rememberScrollState())) {
          box()
          Box(Modifier.height(2000.dp))
        } else box()
      }
    }
    compose.mainClock.advanceTimeBy(100)
  }

  private fun scale() = compose.onNodeWithTag("look", useUnmergedTree = true).getBoundsInRoot().width / 100.dp

  private fun touch(block: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) = compose.onNodeWithTag("touch").performTouchInput(block)

  @Test
  fun `it gives while held, passes its size on release and comes back`() {
    show()
    touch { down(center) }
    compose.mainClock.advanceTimeBy(50)
    assertTrue("on its way ${scale()}", scale() in 0.865f..0.995f)
    compose.mainClock.advanceTimeBy(200)
    assertEquals(.86f, scale(), .005f)
    touch { up() }
    var most = 0f
    repeat(30) {
      compose.mainClock.advanceTimeBy(16)
      most = maxOf(most, scale())
    }
    assertTrue("bouncy: $most", most > 1.005f)
    compose.mainClock.advanceTimeBy(1500)
    assertEquals(1f, scale(), .005f)
    assertEquals(1, taps)
  }

  @Test
  fun `a quick tap still dips`() {
    show()
    touch {
      down(center)
      up()
    }
    var least = 1f
    repeat(20) {
      compose.mainClock.advanceTimeBy(16)
      least = minOf(least, scale())
    }
    assertEquals(.86f, least, .02f)
    assertEquals(1, taps)
  }

  @Test
  fun `reduced motion moves nothing`() {
    show(reduced = true)
    touch { down(center) }
    compose.mainClock.advanceTimeBy(200)
    assertEquals(1f, scale(), 0f)
    touch { up() }
    assertEquals(1, taps)
  }

  @Test
  fun `in a scroller a finger that moves on never presses`() {
    show(scroller = true)
    touch {
      down(center)
      repeat(5) { moveBy(Offset(0f, -10f)) }
    }
    repeat(20) {
      compose.mainClock.advanceTimeBy(16)
      assertEquals(1f, scale(), .001f)
    }
    touch { up() }
    assertEquals(0, taps)
  }

  @Test
  fun `in a scroller a finger that rests presses after a moment, and scrolling lets go`() {
    show(scroller = true)
    touch { down(center) }
    compose.mainClock.advanceTimeBy(32)
    assertEquals(1f, scale(), .001f)
    compose.mainClock.advanceTimeBy(300)
    assertEquals(.86f, scale(), .005f)
    touch { repeat(5) { moveBy(Offset(0f, -10f)) } }
    compose.mainClock.advanceTimeBy(1500)
    assertEquals(1f, scale(), .005f)
    touch { up() }
    assertEquals(0, taps)
  }
}
