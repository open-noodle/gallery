package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.Host
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The parts every screen is made of. */
@RunWith(AndroidJUnit4::class)
class PartsTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var scheme: ColorScheme

  private fun show(content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
    Host {
      scheme = MaterialTheme.colorScheme
      content()
    }
  }

  /** The colour a text is drawn in. */
  private fun SemanticsNodeInteraction.ink(): Color {
    val results = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
    return results.single().layoutInput.style.color
  }

  @Test
  fun `a busy button takes no taps, keeps its name and shows its progress`() {
    var taps = 0
    var busy by mutableStateOf(true)
    show {
      MainButton("Save", { taps++ }, Modifier.testTag("main"), busy = busy)
      DangerButton("Delete", { taps++ }, Modifier.testTag("danger"), busy = busy)
      SecondButton("Retry", { taps++ }, Modifier.testTag("second"), busy = busy)
    }
    for (tag in listOf("main", "danger", "second")) compose.onNodeWithTag(tag).performClick()
    assertEquals(0, taps)
    compose.onNodeWithText("Save").assertExists()
    assertEquals(3, compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().size)
    busy = false
    compose.waitForIdle()
    for (tag in listOf("main", "danger", "second")) compose.onNodeWithTag(tag).performClick()
    assertEquals(3, taps)
    assertEquals(0, compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().size)
  }

  @Test
  fun `a disabled button is not busy`() {
    var taps = 0
    show { MainButton("Save", { taps++ }, Modifier.testTag("main"), enabled = false) }
    compose.onNodeWithTag("main").assertIsNotEnabled().performClick()
    assertEquals(0, taps)
  }

  @Test
  fun `the danger button is the error container's, the main one is not`() {
    show {
      MainButton("Save", {})
      DangerButton("Delete", {})
    }
    assertEquals(scheme.onErrorContainer, compose.onNodeWithText("Delete").ink())
    assertEquals(scheme.onPrimary, compose.onNodeWithText("Save").ink())
  }

  @Test
  fun `a button fills the width unless told not to`() {
    show {
      MainButton("Wide", {}, Modifier.testTag("wide"))
      MainButton("Narrow", {}, Modifier.testTag("narrow"), fill = false)
    }
    val wide = compose.onNodeWithTag("wide").getBoundsInRoot()
    val narrow = compose.onNodeWithTag("narrow").getBoundsInRoot()
    assertTrue("$narrow < $wide", narrow.right - narrow.left < wide.right - wide.left)
  }

  @Test
  fun `a confirmation has its title, Cancel at the start and the verb at the end`() {
    var confirmed = 0
    var dismissed = 0
    show { Confirm("Delete album?", "It goes for everyone.", "Delete", { confirmed++ }, { dismissed++ }) }
    compose.onNodeWithText("Delete album?").assertIsDisplayed()
    val other = compose.onNodeWithTag("other").getBoundsInRoot()
    val confirm = compose.onNodeWithTag("confirm").getBoundsInRoot()
    assertTrue("$other before $confirm", other.right <= confirm.left)
    compose.onNodeWithTag("other").assert(hasText("Cancel"))
    compose.onNodeWithTag("confirm").performClick()
    compose.onNodeWithTag("other").performClick()
    assertEquals(listOf(1, 1), listOf(confirmed, dismissed))
  }

  @Test
  fun `a third choice that throws work away comes first, in red`() {
    var discarded = 0
    show { Confirm("3 photos are marked", "Nothing has been applied yet.", "Apply", {}, {}, other = "Keep going", discard = "Discard marks" to { discarded++ }) }
    val discard = compose.onNodeWithTag("discard").getBoundsInRoot()
    val other = compose.onNodeWithTag("other").getBoundsInRoot()
    val confirm = compose.onNodeWithTag("confirm").getBoundsInRoot()
    assertTrue("$discard before $other", discard.right <= other.left)
    // Three choices may not fit one line: the verb then goes above, at the end.
    assertTrue("$other before $confirm", other.right <= confirm.left || confirm.bottom <= other.top && confirm.right >= other.right)
    assertEquals(scheme.error, compose.onNodeWithText("Discard marks").ink())
    compose.onNodeWithTag("discard").performClick()
    assertEquals(1, discarded)
  }

  @Test
  fun `a destructive confirmation says its verb in red, any other in primary`() {
    var danger by mutableStateOf(true)
    show { Confirm("Delete album?", "It goes for everyone.", "Delete", {}, {}, danger = danger) }
    assertEquals(scheme.error, compose.onNodeWithText("Delete").ink())
    assertEquals(scheme.primary, compose.onNodeWithText("Cancel").ink())
    danger = false
    compose.waitForIdle()
    assertEquals(scheme.primary, compose.onNodeWithText("Delete").ink())
  }

  @Test
  fun `a danger row is red, text and icon`() {
    show {
      ActionRow(Icons.Close, "Leave space", "leave", danger = true) {}
      ActionRow(Icons.Settings, "Settings", "settings") {}
    }
    assertEquals(scheme.error, compose.onNodeWithText("Leave space").ink())
    assertNotEquals(scheme.error, compose.onNodeWithText("Settings").ink())
  }

  @Test
  fun `a round button that is not enabled takes no taps`() {
    var taps = 0
    var enabled by mutableStateOf(false)
    show { RoundButton(Icons.Close, "Close", "close", enabled = enabled) { taps++ } }
    compose.onNodeWithTag("close").assertIsNotEnabled().performClick()
    assertEquals(0, taps)
    enabled = true
    compose.waitForIdle()
    compose.onNodeWithTag("close").performClick()
    assertEquals(1, taps)
    assertEquals("Close", compose.onNodeWithTag("close").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
  }

  @Test
  fun `a choice sheet marks the chosen one and gives back the one tapped`() {
    val picked = mutableListOf<String>()
    show { ChoiceSheet("Sort", listOf("Newest", "Oldest"), { it }, { picked += it }, {}, selected = "Oldest") }
    compose.onNodeWithText("Sort").assertIsDisplayed()
    compose.onNodeWithTag("choice:Oldest").assertIsSelected()
    compose.onNodeWithTag("choice:Newest").assertIsNotSelected().performClick()
    assertEquals(listOf("Newest"), picked)
  }

  @Test
  fun `an empty state has at most one action`() {
    var taps = 0
    show { EmptyState(Icons.CloudOff, "Could not load", "Check the connection.", action = "Retry", onAction = { taps++ }) }
    compose.onNodeWithText("Could not load").assertIsDisplayed()
    compose.onNodeWithTag("empty-action").performClick()
    assertEquals(1, taps)
  }

  /** A value's row, [width] wide, with its count at the end. */
  private fun value(name: String, width: Int) = show { ActionRow(null, name, "row", Modifier.width(width.dp), trailing = { Text("1,204", Modifier.testTag("end")) }, keepsWords = true) {} }

  private fun name(name: String) = compose.onNodeWithText(name, useUnmergedTree = true)

  private fun end() = compose.onNodeWithTag("end", useUnmergedTree = true).getBoundsInRoot()

  /** The lines a text is drawn in. */
  private fun SemanticsNodeInteraction.lines(): List<String> {
    val results = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
    return results.single().run { List(lineCount) { layoutInput.text.text.substring(getLineStart(it), getLineEnd(it)).trim() } }
  }

  @Test
  fun `a value's end stands beside its name while the words fit, also on two lines`() {
    value("United Arab Emirates", 220)
    assertEquals(listOf("United Arab", "Emirates"), name("United Arab Emirates").lines())
    val name = name("United Arab Emirates").getBoundsInRoot()
    assertTrue("${end()} beside $name", end().left >= name.right && end().top < name.bottom)
  }

  @Test
  fun `a value's end goes under its name rather than break a word`() {
    value("Liechtenstein", 160)
    assertEquals(listOf("Liechtenstein"), name("Liechtenstein").lines())
    val name = name("Liechtenstein").getBoundsInRoot()
    val row = compose.onNodeWithTag("row").getBoundsInRoot()
    assertTrue("${end()} under $name", end().top >= name.bottom)
    assertEquals("at the row's end, as in the rows beside it", row.right - 14.dp, end().right)
    assertTrue("$row holds it", end().bottom <= row.bottom)
  }

  @Test
  fun `a word with a hyphen is one word, as the text's own lines have it`() {
    value("Guinea-Bissau", 160)
    assertEquals(listOf("Guinea-Bissau"), name("Guinea-Bissau").lines())
  }
}
