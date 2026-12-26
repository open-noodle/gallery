package de.opennoodle.gallery.feature.editor

import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupRead
import de.opennoodle.gallery.core.rest.editor.ToneChannel
import de.opennoodle.gallery.core.rest.editor.Trim
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The History list, and the histogram with its three switches. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class HistoryScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val calls = FakeCalls(support = AdjustSupport(looks = true, straighten = true), drawing = MarkupRead())
  private val stage = EditorStage(scope, FakePorts(calls))
  private val open get() = stage.opened!!
  private val ready get() = open.session.state.value as EditorState.Ready

  @After fun end() = scope.cancel()

  private fun show(tools: EditTools = EditTools(transforms = true, adjust = true)) {
    stage.open(PHOTO, tools)
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value is EditorState.Ready }
    if (!tools.trim) compose.waitUntil(10_000) { open.samples != null }
    compose.waitForIdle()
  }

  private fun press(tag: String) {
    compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitForIdle()
  }

  private fun slide(tag: String, to: Float) {
    compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }
    compose.waitForIdle()
  }

  private fun step(index: Int) = compose.onNodeWithTag("step-$index")

  @Test
  fun `the list names every step with how much, and a tap goes to it`() {
    show()
    press("look-Noir")
    press("tool-Adjust")
    slide("exposure", 40f)
    press("tool-Crop")
    press("rotate-left")
    press("history")
    step(0).assertTextContains("Opened")
    step(1).assertTextContains("Noir").assertTextContains("100%")
    step(2).assertTextContains("Exposure").assertTextContains("+40")
    step(3).assertTextContains("Rotate 90° counterclockwise").assertIsSelected()
    press("step-1")
    step(1).assertIsSelected()
    step(3).assertIsNotSelected()
    assertEquals(0.0, ready.draft.adjust.straighten, 0.0)
    assertEquals(100.0, ready.draft.look!!.strength, 0.0)
    assertEquals(0, ready.draft.transform.orientation.quarterTurns)
    press("step-3")
    assertEquals(3, ready.draft.transform.orientation.quarterTurns)
    press("step-0")
    assertFalse("as it was opened there is nothing to save", ready.hasChanges)
  }

  @Test
  fun `words that are being typed are a step before the list opens`() {
    show()
    press("tool-Markup")
    compose.runOnIdle {
      open.desk.add(MarkupKind.Text)
      open.desk.change { it.setText("Anna") }
    }
    press("history")
    assertEquals("nothing is open any more", null, ready.history.before)
    compose.onNodeWithTag("step-${ready.history.position}").assertIsSelected()
    press("step-0")
    assertEquals(0, ready.draft.marks.size)
    assertEquals(0, open.desk.draft.marks.size)
  }

  @Test
  fun `a video's trim is in the list too`() {
    calls.trim = Trim(0, 4_000, 4_000)
    show(EditTools(trim = true))
    compose.runOnIdle { open.session.change(ready.draft.copy(trim = Trim(500, 3_000, 4_000))) }
    press("history")
    step(1).assertTextContains("Trim")
    press("step-0")
    assertEquals(0L, ready.draft.trim!!.startMs)
  }

  @Test
  fun `the histogram opens beside Auto, and its switches change what is seen and nothing that is saved`() {
    show()
    press("tool-Adjust")
    compose.onAllNodesWithTag("histogram").assertCountEquals(0)
    press("tones")
    compose.onAllNodesWithTag("histogram").assertCountEquals(1)
    compose.onNodeWithTag("channel-Red").assertIsSelected()
    press("channel-Red")
    compose.onNodeWithTag("channel-Red").assertIsNotSelected()
    compose.onAllNodesWithTag("channels-hint", useUnmergedTree = true).assertCountEquals(1)
    assertEquals(setOf(ToneChannel.Red), open.hiddenTones)
    assertFalse(ready.hasChanges)
    assertEquals(listOf(null), ready.history.steps)
    press("histogram-view")
    press("histogram-Separate")
    assertEquals(ToneView.Separate, open.toneView)
    press("tool-Looks")
    compose.onAllNodesWithTag("histogram").assertCountEquals(0)
    press("tool-Adjust")
    press("channel-Red")
    compose.onAllNodesWithTag("channels-hint", useUnmergedTree = true).assertCountEquals(0)
  }

  @Test
  fun `a server without looks has the histogram as well`() {
    calls.support = AdjustSupport()
    show()
    press("tool-Adjust")
    compose.onAllNodesWithTag("auto").assertCountEquals(0)
    press("tones")
    compose.onAllNodesWithTag("histogram").assertCountEquals(1)
  }

  @Test
  fun `the histogram counts the photo in its new colours`() {
    show()
    val plain = open.samples!!.small.tones(Adjust.Neutral)
    val brighter = open.samples!!.small.tones(Adjust(exposure = 60.0, straighten = 3.0))
    assertEquals(200 * 150, plain.brightness.sum())
    assertEquals(200 * 150, brighter.brightness.sum())
    assertEquals(true, brighter.brightness.indexOfFirst { it > 0 } > plain.brightness.indexOfFirst { it > 0 })
  }

  @Test
  fun `a colour that is switched off is taken out of the photo alone`() {
    assertNull(toneFilter(emptySet()))
    assertEquals(ColorFilter.lighting(Color(0f, 1f, 1f), Color.Black), toneFilter(setOf(ToneChannel.Red)))
  }
}
