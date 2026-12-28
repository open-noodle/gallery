package de.opennoodle.gallery.feature.editor

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.LensId
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupRead
import kotlinx.coroutines.CompletableDeferred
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

/** The Lenses tab: faces come from the server, and a lens is one of the photo's marks (`LensTests.swift`). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class LensScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val faces = listOf(listOf(.2, .3, .3, .3), listOf(.6, .4, .7, .4))
  private val cat = MarkupMark(MarkupKind.Lens, listOf(.2, .3, .3, .3), "#ffffff", width = 1.0, lens = LensId.Cat)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val ports = FakePorts(FakeCalls(support = AdjustSupport(looks = true, straighten = true), drawing = MarkupRead(), eyes = faces))
  private val calls get() = ports.calls
  private val stage = EditorStage(scope, ports)

  @After fun end() = scope.cancel()

  private val ready get() = stage.opened!!.session.state.value as EditorState.Ready
  private val lenses get() = ready.draft.marks.filter { it.kind == MarkupKind.Lens }

  private fun show(tab: String? = "Lenses", here: PhotoHere? = null) {
    if (here == null) stage.open(PHOTO, EditTools(transforms = true, adjust = true)) else stage.open(here)
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value is EditorState.Ready && stage.opened?.samples != null }
    compose.waitForIdle()
    if (tab != null) press("tool-$tab")
  }

  private fun press(tag: String) {
    compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitForIdle()
  }

  private fun save() {
    press("save")
    compose.waitUntil(10_000) { stage.opened == null }
  }

  private fun assertGone(tag: String) = assertTrue(tag, compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

  @Test
  fun `only a server that knows them offers them`() {
    calls.eyes = null
    show("Markup")
    assertGone("tool-Lenses")
  }

  @Test
  fun `a lens is put on every face and saved with what it bends`() {
    show()
    press("lens-BigEyes")
    assertEquals(faces, lenses.map { it.points })
    compose.onNodeWithTag("lens-BigEyes").assertIsSelected()
    press("tool-Looks")
    press("tool-Lenses")
    assertEquals("asked once", 1, calls.eyesAsked)
    save()
    assertEquals(listOf(LensId.BigEyes, LensId.BigEyes), calls.sent!!.marks.map { it.lens })
    assertTrue(calls.sent!!.bends.all { it.isNotEmpty() })
  }

  /** Chosen before the server answered, it waits for the faces. */
  @Test
  fun `a lens waits for the faces`() {
    calls.looking = CompletableDeferred()
    show()
    press("lens-Cat")
    assertEquals(emptyList<MarkupMark>(), lenses)
    assertEquals(LensId.Cat, stage.opened!!.waitingLens)
    compose.runOnIdle { calls.looking!!.complete(Unit) }
    compose.waitForIdle()
    assertEquals(faces, lenses.map { it.points })
    assertNull(stage.opened!!.waitingLens)
  }

  @Test
  fun `a lens that waited is forgotten once its tab is left`() {
    calls.looking = CompletableDeferred()
    show()
    press("lens-Cat")
    press("tool-Crop")
    compose.runOnIdle { calls.looking!!.complete(Unit) }
    compose.waitForIdle()
    assertEquals(emptyList<MarkupMark>(), lenses)
  }

  @Test
  fun `without an answer it is put on by hand, and the server is asked again`() {
    show("Looks")
    calls.failing = AppError.Unreachable
    press("tool-Lenses")
    compose.onNodeWithTag("lens-hint", useUnmergedTree = true).assertExists()
    press("lens-Cat")
    assertEquals(1, lenses.size)
    assertEquals("its two dots show", 0, stage.opened!!.desk.draft.selection)
    calls.failing = null
    press("tool-Looks")
    press("tool-Lenses")
    assertEquals(faces, stage.opened!!.faces)
    assertEquals("it stays where it is", 1, lenses.size)
  }

  @Test
  fun `a saved lens opens and is no change, and can be taken off`() {
    calls.drawing = MarkupRead(listOf(cat))
    show()
    compose.onNodeWithTag("lens-Cat").assertIsSelected()
    compose.onNodeWithTag("save").assertIsNotEnabled()
    press("lens-None")
    assertEquals(emptyList<MarkupMark>(), lenses)
    save()
    assertTrue("${calls.calls}", "no markup" in calls.calls)
  }

  /** All the typing is one step, and an empty stamp is still a lens. */
  @Test
  fun `the time is when the photo was taken, until someone writes something else`() {
    show()
    press("lens-Time")
    assertTrue("${lenses[0].text}", "20" in lenses[0].text!!)
    compose.onNodeWithTag("lens-text").performTextReplacement("Summer")
    compose.onNodeWithTag("lens-text").performTextReplacement("Summer 26")
    compose.waitForIdle()
    assertEquals(listOf("Summer 26", "Summer 26"), lenses.map { it.text })
    press("undo")
    assertTrue("${lenses[0].text}", "20" in lenses[0].text!!)
    press("redo")
    compose.onNodeWithTag("lens-text").assertTextContains("Summer 26")
    press("lens-Cat")
    assertNull(lenses[0].text)
    press("lens-Time")
    assertEquals("what was written comes back", "Summer 26", lenses[0].text)
  }

  @Test
  fun `its strength is of all of them`() {
    show()
    press("lens-Blinds")
    compose.onNodeWithTag("lens-strength").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
    compose.waitForIdle()
    assertEquals(listOf(40.0, 40.0), lenses.map { it.opacity })
    press("lens-Cat")
    assertEquals("the next one is as strong", listOf(40.0, 40.0), lenses.map { it.opacity })
  }

  /** Lenses are pulled on their tab and drawings on theirs. */
  @Test
  fun `drawing comes back as it was`() {
    show("Markup")
    press("tool-Lenses")
    assertTrue(stage.opened!!.desk.draft.isLenses)
    press("lens-Cat")
    press("tool-Markup")
    assertTrue(!stage.opened!!.desk.draft.isLenses && stage.opened!!.desk.draft.tool.kind == MarkupKind.Pen)
  }

  /** Nobody looks for faces there, and it is offered all the same. */
  @Test
  fun `a photo of this phone wears one too`() {
    show(here = HERE)
    press("lens-Santa")
    assertEquals(1, lenses.size)
    compose.onNodeWithTag("save").assertIsEnabled()
    save()
    assertEquals(1, ports.phone.added.size)
  }

  @Test
  fun `a sticker without its picture closes the drawing`() {
    calls.drawing = MarkupRead(listOf(MarkupMark(MarkupKind.Picture, listOf(.5, .5), width = 200.0, picture = "somebody's")))
    show(null)
    assertGone("tool-Markup")
    assertGone("tool-Lenses")
  }

  @Test
  fun `an uploaded sticker is put on the photo`() {
    ports.own = FakeStickers("one", "two")
    show("Markup")
    press("markup-stickers")
    compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("own-sticker-two"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    press("own-sticker-two")
    assertEquals(listOf("two"), ready.draft.marks.map { it.picture })
  }
}
