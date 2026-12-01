package de.opennoodle.gallery.ui.design.shell

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.Host
import de.opennoodle.gallery.ui.design.lastHaptic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupingRowTest {
  @get:Rule val compose = createComposeRule()

  private class Control : GroupingControl {
    override var current by mutableStateOf(Grouping.All)
    val chosen = mutableListOf<Grouping>()
    override fun choose(grouping: Grouping) {
      chosen += grouping
      current = grouping
    }
  }

  private val control = Control()
  private lateinit var view: View
  private lateinit var input: InputModeManager
  private var tail by mutableFloatStateOf(0f)
  private var fontScale by mutableFloatStateOf(1f)
  private var direction by mutableStateOf(LayoutDirection.Ltr)

  private fun show(reduced: Boolean = false) = compose.setContent {
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale), LocalLayoutDirection provides direction) {
      input = LocalInputModeManager.current
      Host(reduced, { view = it }) { GroupingRow(control, Modifier.size(300.dp, 46.dp).testTag("row"), { tail }) }
    }
  }

  private fun part(grouping: Grouping) = compose.onNodeWithTag("grouping:$grouping")

  @Test
  fun `one of three is selected, and a tap selects another once with a tick`() {
    show()
    part(Grouping.Years).assertIsNotSelected().assertTextEquals("Years")
    part(Grouping.All).assertIsSelected()
    part(Grouping.Years).performClick().assertIsSelected()
    part(Grouping.All).assertIsNotSelected()
    assertEquals(HapticFeedbackConstants.SEGMENT_TICK, view.lastHaptic)
    part(Grouping.Years).performClick()
    assertEquals("not again", listOf(Grouping.Years), control.chosen)
  }

  @Test
  fun `the three share the row, less the button at its end`() {
    show()
    assertEquals(100f, part(Grouping.Months).getBoundsInRoot().width.value, 1f)
    tail = 1f
    assertEquals((300f - 44) / 3, part(Grouping.Months).getBoundsInRoot().width.value, 1f)
    direction = LayoutDirection.Rtl
    assertTrue(part(Grouping.Years).getBoundsInRoot().left > part(Grouping.All).getBoundsInRoot().left)
  }

  @Test
  fun `words that do not fit shrink instead of being cut`() {
    fontScale = 2f
    show()
    for (text in listOf("Years", "Months", "All")) {
      val box = compose.onNodeWithText(text, useUnmergedTree = true).getBoundsInRoot()
      assertTrue("$text $box", box.width < 94.dp)
    }
  }

  @Test
  fun `the keyboard selects`() {
    show()
    compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
    part(Grouping.Months).performSemanticsAction(SemanticsActions.RequestFocus)
    part(Grouping.Months).performKeyInput { pressKey(Key.Enter) }
    part(Grouping.Months).assertIsSelected()
  }
}
