package de.opennoodle.gallery.feature.editor

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The editor as a user meets it (`edit.page.dart`, the web's editor): what each server's photo offers, what a tap sends, undo,
 * leaving with changes, the server going and coming back, and a process that ended.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class EditorScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val ports = FakePorts()
  private val calls get() = ports.calls
  private val stage = EditorStage(scope, ports)
  private val gallery = EditTools(transforms = true, adjust = true)

  @After fun end() = scope.cancel()

  private fun show(tools: EditTools = gallery) {
    stage.open(PHOTO, tools)
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    readyOrFailed()
  }

  private fun readyOrFailed() = compose.waitUntil(10_000) { stage.opened?.session?.state?.value.let { it is EditorState.Ready || it is EditorState.Failed } }

  private fun tap(tag: String) {
    val node = compose.onNodeWithTag(tag, useUnmergedTree = true)
    // Only the panel scrolls; the bar above it does not.
    try {
      node.performScrollTo()
    } catch (_: AssertionError) {
    }
    node.performClick()
    compose.waitForIdle()
  }

  private fun saved() = compose.waitUntil(10_000) { stage.opened == null }

  @Test
  fun `a photo on a Gallery has crop and colours, on stock Immich crop alone`() {
    show()
    compose.onNodeWithTag("tool-Crop", useUnmergedTree = true).assertIsDisplayed()
    compose.onNodeWithTag("tool-Adjust", useUnmergedTree = true).assertIsDisplayed()
    stage.close()
    stage.open(PHOTO, EditTools(transforms = true))
    readyOrFailed()
    compose.waitForIdle()
    assertTrue(compose.onAllNodes(hasTestTag("tool-Adjust"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    compose.onNodeWithTag("rotate-right", useUnmergedTree = true).assertIsDisplayed()
    assertTrue("stock Immich is never asked for colours", calls.calls.none { it.startsWith("adjust") })
  }

  @Test
  fun `a turn is saved as the server's edit, and the editor closes for the viewer beneath`() {
    show()
    compose.onNodeWithTag("save").assertIsNotEnabled()
    tap("rotate-right")
    compose.onNodeWithTag("save").assertIsEnabled()
    tap("save")
    saved()
    assertEquals(listOf("edits ${listOf(EditAction.Rotate(90))}"), calls.calls)
    assertEquals(listOf(PHOTO), ports.saved)
  }

  @Test
  fun `undo and redo step through the changes, and undoing all of them leaves nothing to save`() {
    show()
    tap("rotate-right")
    tap("flip-horizontal")
    tap("undo")
    tap("undo")
    compose.onNodeWithTag("save").assertIsNotEnabled()
    compose.onNodeWithTag("undo").assertIsNotEnabled()
    tap("redo")
    compose.onNodeWithTag("save").assertIsEnabled()
    tap("save")
    saved()
    assertEquals(listOf("edits ${listOf(EditAction.Rotate(90))}"), calls.calls)
  }

  @Test
  fun `leaving with changes asks first, and discarding sends nothing`() {
    show()
    tap("rotate-left")
    tap("editor-close")
    compose.onNodeWithTag("other").performClick()
    compose.waitForIdle()
    assertTrue("still open after cancel", stage.opened != null)
    tap("editor-close")
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertNull(stage.opened)
    assertEquals(emptyList<String>(), calls.calls)
    assertEquals(emptyList<Any>(), ports.saved)
  }

  @Test
  fun `leaving without changes asks nothing`() {
    show()
    tap("editor-close")
    assertNull(stage.opened)
  }

  @Test
  fun `a shape crops the photo to it, from its middle`() {
    show()
    tap("ratio-Square")
    tap("save")
    saved()
    assertEquals(listOf("edits ${listOf(EditAction.Crop(50, 0, 300, 300))}"), calls.calls)
  }

  @Test
  fun `colours are drawn and saved apart from the crop`() {
    show()
    tap("tool-Adjust")
    compose.onNodeWithTag("exposure").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
    compose.waitForIdle()
    compose.onNodeWithText("+40").assertIsDisplayed()
    tap("invert")
    tap("save")
    saved()
    assertEquals(listOf("adjust ${Adjust(exposure = 40.0, invert = true)}"), calls.calls)
  }

  @Test
  fun `a side of the crop is a value a screen reader sets`() {
    show()
    compose.onNodeWithTag("crop-left", useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(.25f) }
    compose.waitForIdle()
    tap("save")
    saved()
    assertEquals(listOf("edits ${listOf(EditAction.Crop(100, 0, 300, 300))}"), calls.calls)
  }

  @Test
  fun `a reset goes back to the photo as taken, and is one step undo takes back`() {
    calls.edits = listOf(EditAction.Crop(0, 0, 200, 300), EditAction.Rotate(180))
    calls.adjust = Adjust(contrast = 20.0)
    show()
    tap("reset")
    tap("undo")
    compose.onNodeWithTag("save").assertIsNotEnabled()
    tap("reset")
    tap("save")
    saved()
    assertEquals(listOf("adjust ${Adjust.Neutral}", "edits []"), calls.calls)
  }

  @Test
  fun `without the server the editor says so plainly, and opens when it is back`() {
    calls.failing = AppError.Unreachable
    ports.online.value = false
    show()
    compose.onNodeWithTag("editor-problem").assertTextContains("Editing needs the server", substring = true)
    calls.failing = null
    ports.online.value = true
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value is EditorState.Ready }
  }

  @Test
  fun `the server going while open keeps the changes and holds the save until it is back`() {
    show()
    tap("rotate-right")
    ports.online.value = false
    compose.waitForIdle()
    compose.onNodeWithTag("editor-notice", useUnmergedTree = true).assertTextContains("Your changes stay here", substring = true)
    compose.onNodeWithTag("save").assertIsNotEnabled()
    ports.online.value = true
    compose.waitForIdle()
    compose.onNodeWithTag("save").assertIsEnabled()
    tap("save")
    saved()
    assertEquals(1, calls.calls.size)
  }

  @Test
  fun `what the server refuses is said in its words, and the changes stay`() {
    show()
    tap("rotate-right")
    calls.refuseSaves = AppError.Validation("Asset dimensions are not available for editing")
    tap("save")
    compose.waitUntil(10_000) { (stage.opened?.session?.state?.value as? EditorState.Ready)?.error != null }
    compose.onNodeWithTag("editor-notice", useUnmergedTree = true).assertTextContains("Asset dimensions are not available", substring = true)
    compose.onNodeWithTag("save").assertIsEnabled()
  }

  @Test
  fun `edits of a newer app are shown as they are and not offered`() {
    calls.edits = listOf(EditAction.Unknown("perspective"))
    show()
    compose.onNodeWithTag("editor-notice", useUnmergedTree = true).assertTextContains("newer app", substring = true)
    compose.onNodeWithTag("rotate-right", useUnmergedTree = true).assertIsNotEnabled()
    // Colours are a table of their own and stay offered.
    tap("tool-Adjust")
    compose.onNodeWithTag("invert", useUnmergedTree = true).assertIsEnabled()
  }

  @Test
  fun `a video is trimmed by its handles and played from the original`() {
    calls.trim = null
    show(EditTools(trim = true))
    compose.onNodeWithTag("trim-start", useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(.25f) }
    compose.onNodeWithTag("trim-end", useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(.75f) }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    tap("trim-play")
    assertTrue(ports.clip.playing)
    assertEquals("plays from the kept part's start", 1_000L, ports.clip.at)
    // It reaches the end of the kept part, and stops back at its start.
    ports.clip.at = 3_100
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    assertTrue(!ports.clip.playing)
    assertEquals(1_000L, ports.clip.at)
    tap("save")
    saved()
    assertEquals(listOf("trim 1000-3000"), calls.calls)
    assertTrue("the player goes with the editor", ports.clip.released)
  }

  @Test
  fun `a trimmed video can be made whole again, which removes the trim`() {
    calls.trim = de.opennoodle.gallery.core.rest.editor.Trim(500, 2_250, 4_000)
    show(EditTools(trim = true))
    tap("trim-whole")
    tap("save")
    saved()
    assertEquals(listOf("trim 0-4000"), calls.calls)
  }

  @Test
  fun `after the process ended it opens with what it showed, undo included`() {
    show()
    tap("rotate-right")
    tap("tool-Adjust")
    tap("invert")
    val text = stage.save()
    stage.close()
    val again = EditorStage(scope, ports)
    again.restore(text)
    compose.waitUntil(10_000) { again.opened?.session?.state?.value is EditorState.Ready }
    val ready = again.opened!!.session.state.value as EditorState.Ready
    assertEquals(1, ready.draft.transform.orientation.quarterTurns)
    assertTrue(ready.draft.adjust.invert)
    assertEquals("the tool shown", 1, again.opened!!.tool)
    again.opened!!.session.undo()
    assertTrue(!(again.opened!!.session.state.value as EditorState.Ready).draft.adjust.invert)
  }
}
