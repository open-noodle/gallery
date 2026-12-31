package de.opennoodle.gallery.feature.editor

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.CropGuide
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.core.rest.editor.Portrait
import de.opennoodle.gallery.core.rest.editor.PortraitLight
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

  private val draft get() = (stage.opened!!.session.state.value as EditorState.Ready).draft

  /** A server with the web editor's looks and straightening, and the photo's small copies made. */
  private fun showNewest() {
    calls.support = AdjustSupport(looks = true, straighten = true)
    show()
    compose.waitUntil(10_000) { stage.opened?.samples != null }
  }

  private fun slide(tag: String, to: Float) {
    compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }
    compose.waitForIdle()
  }

  @Test
  fun `looks come first where the server has them, and one tap is saved as its sliders`() {
    showNewest()
    compose.onNodeWithTag("look-Original", useUnmergedTree = true).assertIsSelected()
    tap("look-Film")
    compose.onNodeWithTag("look-Film", useUnmergedTree = true).assertIsSelected()
    slide("look-strength", 50f)
    compose.onNodeWithText("50%").assertExists()
    tap("tool-Adjust")
    compose.onNodeWithTag("fade").assertExists()
    tap("save")
    saved()
    assertEquals(listOf("adjust ${Look.Film.adjust(50.0)}"), calls.calls)
  }

  @Test
  fun `a slider moved by hand ends the look, and undo brings it back`() {
    showNewest()
    tap("look-Noir")
    tap("tool-Adjust")
    slide("warmth", 25f)
    assertNull(draft.look)
    assertEquals(25.0, draft.adjust.warmth, 0.0)
    tap("undo")
    assertEquals(Look.Noir, draft.look?.look)
  }

  @Test
  fun `Auto sets the sliders and keeps the straightening`() {
    showNewest()
    tap("tool-Crop")
    slide("straighten", 4f)
    tap("tool-Adjust")
    tap("auto")
    assertEquals(4.0, draft.adjust.straighten, 0.0)
    assertTrue("the test picture's brightest tones are lifted", draft.adjust.exposure > 0)
    assertNull(draft.look)
  }

  @Test
  fun `the colours stand beside the looks, and after the crop on a server without them`() {
    val tools = EditTools(transforms = true, adjust = true)
    assertEquals(listOf(EditorTool.Looks, EditorTool.Adjust, EditorTool.Crop), EditorTool.of(tools, AdjustSupport(looks = true)))
    assertEquals(listOf(EditorTool.Crop, EditorTool.Adjust), EditorTool.of(tools, AdjustSupport()))
  }

  @Test
  fun `a server without looks offers neither them nor straightening, and is sent only what it knows`() {
    show()
    assertTrue(compose.onAllNodes(hasTestTag("tool-Looks"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    assertTrue(compose.onAllNodes(hasTestTag("straighten"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    tap("tool-Adjust")
    for (tag in listOf("auto", "warmth")) assertTrue(tag, compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
  }

  /** The same on a server that makes depth maps, with Portrait open. */
  private fun showPortrait() {
    calls.support = AdjustSupport(looks = true, straighten = true, portrait = true)
    ports.makesDepth = true
    show()
    compose.waitUntil(10_000) { stage.opened?.samples != null }
    tap("tool-Portrait")
    compose.waitUntil(10_000) { stage.opened!!.depth is Depth.Ready }
    compose.waitForIdle()
  }

  @Test
  fun `a tap on the photo keeps what is there sharp, and is one step undo takes back`() {
    showPortrait()
    compose.onNodeWithTag("focus").assertIsNotEnabled()
    compose.onNodeWithTag("editor-canvas").performTouchInput { click(androidx.compose.ui.geometry.Offset(centerX, centerY)) }
    compose.waitForIdle()
    val portrait = draft.adjust.portrait
    assertEquals(50.0, portrait.blur, 0.0)
    assertEquals(80.0, portrait.focus, 0.0)
    assertEquals(.5, portrait.lightX, .01)
    compose.onNodeWithText("ƒ/4.7").assertExists()
    tap("save")
    saved()
    assertEquals(listOf("adjust ${Adjust(portrait = portrait)}"), calls.calls)
  }

  @Test
  fun `a tap beside the photo changes nothing`() {
    showPortrait()
    compose.onNodeWithTag("editor-canvas").performTouchInput { click(androidx.compose.ui.geometry.Offset(4f, 4f)) }
    compose.waitForIdle()
    compose.onNodeWithTag("save").assertIsNotEnabled()
  }

  @Test
  fun `a light falls on the subject and has a strength, and a slider is one step`() {
    showPortrait()
    tap("light-Stage")
    compose.onNodeWithTag("light-Stage", useUnmergedTree = true).assertIsSelected()
    slide("light-strength", 40f)
    assertEquals(PortraitLight.Stage, draft.adjust.portrait.light)
    assertEquals(40.0, draft.adjust.portrait.lightStrength, 0.0)
    assertEquals("someone near", 80.0, draft.adjust.portrait.focus, 0.0)
    slide("backdrop", -30f)
    compose.onNodeWithText("-30").assertExists()
    tap("undo")
    tap("undo")
    tap("undo")
    compose.onNodeWithTag("save").assertIsNotEnabled()
  }

  @Test
  fun `the depth map is shown until something changes`() {
    showPortrait()
    tap("show-depth")
    assertTrue(stage.opened!!.showsDepth)
    slide("blur", 30f)
    assertTrue(!stage.opened!!.showsDepth)
  }

  @Test
  fun `a depth map that cannot be had is asked for again`() {
    ports.depthFailing = AppError.Unreachable
    calls.support = AdjustSupport(looks = true, straighten = true, portrait = true)
    ports.makesDepth = true
    show()
    tap("tool-Portrait")
    compose.onNodeWithTag("depth-state").assertTextContains("couldn't be worked out", substring = true)
    ports.depthFailing = null
    tap("depth-retry")
    compose.onNodeWithTag("blur").assertExists()
    assertEquals(2, ports.depthAsked)
  }

  @Test
  fun `Portrait is offered where depth maps are made, and on a photo that has one already`() {
    val newest = AdjustSupport(looks = true, straighten = true, portrait = true)
    assertEquals(listOf(EditorTool.Looks, EditorTool.Adjust, EditorTool.Portrait, EditorTool.Crop), EditorTool.of(gallery, newest, hasDepth = true))
    assertTrue(EditorTool.Portrait !in EditorTool.of(gallery, newest))
    assertTrue(EditorTool.Portrait !in EditorTool.of(gallery, newest.copy(portrait = false), hasDepth = true))
    calls.support = newest
    calls.adjust = Adjust(portrait = Portrait(blur = 60.0, focus = 80.0))
    show()
    compose.onNodeWithTag("tool-Portrait", useUnmergedTree = true).assertExists()
    assertEquals("its blur shows at once", 1, ports.depthAsked)
  }

  @Test
  fun `a mirrored photo is straightened the way it is seen`() {
    showNewest()
    tap("tool-Crop")
    tap("flip-horizontal")
    slide("straighten", 5f)
    compose.onNodeWithText("5.0°").assertExists()
    assertEquals(-5.0, draft.adjust.straighten, 0.0)
  }

  @Test
  fun `Auto-straighten says so when nothing is there to go by or the photo is straight`() {
    showNewest()
    tap("tool-Crop")
    // Its quarters meet in one level and one upright line.
    tap("straighten-auto")
    compose.waitUntil(10_000) { stage.opened!!.straightened != null }
    compose.waitForIdle()
    compose.onNodeWithTag("crop-hint").assertTextContains("already straight", substring = true)
    slide("straighten", 2f)
    assertNull(stage.opened!!.straightened)
  }

  /** A look or another tool moves nothing: not the panel, and so not the photo either. */
  @Test
  fun `every tool has the same panel, and Strength waits for a look`() {
    showNewest()
    fun height() = compose.onNodeWithTag("editor-canvas").fetchSemanticsNode().size.height
    tap("tool-Looks")
    val before = height()
    compose.onNodeWithTag("look-strength").assertIsNotEnabled()
    tap("look-Golden")
    compose.onNodeWithTag("look-strength").assertIsEnabled()
    for (tool in listOf("Adjust", "Crop", "Looks")) {
      tap("tool-$tool")
      assertEquals(tool, before, height())
    }
  }

  @Test
  fun `the guide lines chosen are kept for the next photo`() {
    show()
    tap("guides")
    compose.onNodeWithTag("choice:spiral").performClick()
    compose.waitForIdle()
    tap("guide-turn")
    assertEquals(CropGuideChoice(CropGuide.Spiral, 1), ports.cropGuide)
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
    tap("more")
    tap("reset")
    tap("undo")
    compose.onNodeWithTag("save").assertIsNotEnabled()
    tap("more")
    tap("reset")
    tap("save")
    saved()
    assertEquals(listOf("no adjust", "edits []"), calls.calls)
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
    compose.onNodeWithTag("editor-notice").assertTextContains("Your changes stay here", substring = true)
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
    compose.onNodeWithTag("editor-notice").assertTextContains("Asset dimensions are not available", substring = true)
    compose.onNodeWithTag("save").assertIsEnabled()
  }

  @Test
  fun `edits of a newer app are shown as they are and not offered`() {
    calls.edits = listOf(EditAction.Unknown("perspective"))
    show()
    compose.onNodeWithTag("editor-notice").assertTextContains("newer app", substring = true)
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
    tap("more")
    tap("reset")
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
    assertEquals("the tool shown", EditorTool.Adjust, again.opened!!.tool)
    again.opened!!.session.undo()
    assertTrue(!(again.opened!!.session.state.value as EditorState.Ready).draft.adjust.invert)
  }

  private val copying = gallery.copy(copies = true)

  @Test
  fun `a copy is made of what is on the screen, and the photo itself is left alone`() {
    show(copying)
    tap("tool-Crop")
    tap("rotate-right")
    tap("more")
    compose.onNodeWithTag("save-copy").assertIsEnabled().performClick()
    saved()
    assertEquals(listOf("copy ${listOf(EditAction.Rotate(90))} null"), calls.calls)
    assertEquals("the copy arrives by the sync", listOf(PHOTO), ports.saved)
    compose.onNodeWithText("Copy saved. You'll find it in this photo's stack.").assertIsDisplayed()
  }

  @Test
  fun `there is nothing to copy of an untouched photo`() {
    show(copying)
    tap("more")
    compose.onNodeWithTag("save-copy").assertIsNotEnabled()
  }

  @Test
  fun `a copy that is in no stack says only where it went`() {
    calls.stacks = false
    calls.edits = listOf(EditAction.Rotate(90))
    show(copying)
    compose.onNodeWithTag("save").assertIsNotEnabled()
    tap("more")
    compose.onNodeWithTag("save-copy").performClick()
    saved()
    compose.onNodeWithText("Copy saved to your photos").assertIsDisplayed()
  }

  @Test
  fun `a copy that fails says so and keeps the changes`() {
    calls.refuseSaves = AppError.Bug(IllegalStateException())
    show(copying)
    tap("tool-Crop")
    tap("rotate-right")
    tap("more")
    compose.onNodeWithTag("save-copy").performClick()
    compose.waitUntil(10_000) { (stage.opened?.session?.state?.value as? EditorState.Ready)?.error != null }
    compose.onNodeWithText("Unable to save a copy").assertExists()
    assertEquals(1, draft.transform.orientation.quarterTurns)
    calls.refuseSaves = null
    tap("save")
    saved()
    assertEquals(listOf("edits ${listOf(EditAction.Rotate(90))}"), calls.calls)
  }

  @Test
  fun `no copy where the server makes none, nor of edits this app cannot send`() {
    show()
    tap("more")
    compose.onNodeWithTag("reset").assertExists()
    assertGone("save-copy")
    stage.close()
    calls.edits = listOf(EditAction.Unknown("perspective"))
    stage.open(PHOTO, copying)
    readyOrFailed()
    compose.waitForIdle()
    tap("more")
    assertGone("save-copy")
  }

  @Test
  fun `a copy waits for the server like saving does, and is still offered after the process ended`() {
    calls.edits = listOf(EditAction.Rotate(90))
    show(copying)
    tap("more")
    compose.onNodeWithTag("save-copy").assertIsEnabled()
    ports.online.value = false
    compose.waitForIdle()
    compose.onNodeWithTag("save-copy").assertIsNotEnabled()
    val text = stage.save()
    stage.close()
    val again = EditorStage(scope, ports)
    again.restore(text)
    assertEquals(copying, again.opened!!.tools)
  }

  /** A photo of this phone, with no server in reach. */
  private fun showHere(here: PhotoHere = HERE) {
    ports.online.value = false
    stage.open(here)
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    readyOrFailed()
  }

  private fun assertGone(tag: String) = assertTrue(tag, compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

  @Test
  fun `a photo only the phone has is edited without a server, and saved as another one`() {
    showHere()
    for (tool in listOf("Looks", "Adjust", "Crop")) compose.onNodeWithTag("tool-$tool", useUnmergedTree = true).assertExists()
    assertGone("tool-Portrait")
    compose.onNodeWithTag("editor-notice").assertTextContains("Saving adds a new photo")
    compose.onNodeWithTag("editor-notice").assertContentDescriptionEquals("This photo is only on this device. Saving adds a new photo and leaves this one as it is.")
    compose.onNodeWithTag("save").assertIsNotEnabled()
    tap("tool-Crop")
    tap("rotate-right")
    compose.onNodeWithTag("save").assertIsEnabled()
    tap("save")
    saved()
    assertEquals(listOf("IMG_7_edited.jpg"), ports.phone.added)
    assertEquals("no server was asked", emptyList<String>(), calls.calls)
    assertEquals("nor is one told", emptyList<Any>(), ports.saved)
    compose.onNodeWithText("Saved as a new photo on this device").assertIsDisplayed()
  }

  /** One line, which a tap opens and a swipe puts away for as long as the editor is open. */
  @Test
  fun `it says in one line what a save does, and a tap says why`() {
    showHere(HERE.copy(isOnServer = true, isMotion = true))
    val note = compose.onNodeWithTag("editor-notice")
    val line = note.fetchSemanticsNode().size.height
    note.assertTextContains("Saving adds a new photo")
    note.performClick()
    note.assertTextContains("The server can't be reached", substring = true)
    note.assertTextContains("The new photo has no motion.", substring = true)
    assertTrue(note.fetchSemanticsNode().size.height > line)
    note.performClick()
    note.performTouchInput { swipe(center, center + Offset(width * .1f, 0f), 400) }
    compose.waitForIdle()
    note.assertIsDisplayed()
    note.performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertGone("editor-notice")
    tap("tool-Adjust")
    assertGone("editor-notice")
  }

  /** As the details of a photo: a finger pulls it up, and the photo keeps to what is left. */
  @Test
  fun `the panel is pulled up for more of its tools, and down again from their top`() {
    showNewest()
    tap("tool-Adjust")
    fun canvas() = compose.onNodeWithTag("editor-canvas").fetchSemanticsNode().size.height
    val low = canvas()
    val panel = compose.onNodeWithTag("editor-panel")
    // Not far enough: it goes back.
    panel.performTouchInput { swipe(center, center - Offset(0f, 40f), 1_000) }
    compose.waitForIdle()
    assertEquals(low, canvas())
    panel.performTouchInput { swipe(bottomCenter - Offset(0f, 20f), topCenter, 600) }
    compose.waitForIdle()
    val high = canvas()
    assertTrue("$high of $low", high < low * .8f && high > low / 3)
    tap("tool-Looks")
    assertEquals("it stays up for the next tool", high, canvas())
    tap("tool-Adjust")
    // Up, it scrolls, and scrolls back before it goes down.
    panel.performTouchInput { swipe(center, center - Offset(0f, 300f), 600) }
    compose.waitForIdle()
    assertEquals(high, canvas())
    panel.performTouchInput { swipe(center, center + Offset(0f, 100f), 600) }
    compose.waitForIdle()
    assertEquals(high, canvas())
    tap("editor-handle")
    assertEquals(low, canvas())
  }

  @Test
  fun `a server that turns out to be away leaves the photo of this phone`() {
    calls.failing = AppError.Unreachable
    stage.open(PHOTO, gallery, HERE.copy(isOnServer = true))
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    compose.waitUntil(10_000) { stage.opened?.here != null && stage.opened?.session?.state?.value is EditorState.Ready }
    compose.onNodeWithTag("editor-notice").assertIsDisplayed()
    assertGone("editor-problem")
    tap("tool-Crop")
    tap("rotate-right")
    compose.onNodeWithTag("save").assertIsEnabled()
  }

  @Test
  fun `a server that refuses is not away`() {
    calls.failing = AppError.Forbidden
    stage.open(PHOTO, gallery, HERE.copy(isOnServer = true))
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    readyOrFailed()
    compose.onNodeWithTag("editor-problem").assertIsDisplayed()
    assertNull(stage.opened!!.here)
  }

  @Test
  fun `a full phone says so and keeps the changes`() {
    ports.phone.full = true
    showHere()
    tap("tool-Crop")
    tap("rotate-right")
    tap("save")
    compose.waitUntil(10_000) { (stage.opened?.session?.state?.value as? EditorState.Ready)?.error != null }
    compose.onNodeWithText("Not enough space on this device").assertExists()
    ports.phone.full = false
    tap("save")
    saved()
    assertEquals(1, ports.phone.added.size)
  }

  @Test
  fun `a file that is gone is tried again`() {
    ports.phone.unreadable = true
    showHere()
    compose.onNodeWithTag("editor-problem").assertIsDisplayed()
    ports.phone.unreadable = false
    tap("retry")
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value is EditorState.Ready }
  }

  @Test
  fun `a photo of the phone comes back after the process ended`() {
    showHere()
    tap("tool-Crop")
    tap("rotate-right")
    val text = stage.save()
    stage.close()
    val again = EditorStage(scope, ports)
    again.restore(text)
    compose.waitUntil(10_000) { again.opened?.session?.state?.value is EditorState.Ready }
    assertEquals(HERE, again.opened!!.here)
    assertEquals(1, (again.opened!!.session.state.value as EditorState.Ready).draft.transform.orientation.quarterTurns)
  }
}
