package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageAxis
import de.opennoodle.gallery.core.model.create.CollageFont
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.rest.editor.Look
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class CollagePageTest {
  @get:Rule val compose = createComposeRule()
  private lateinit var ports: FakePorts
  private lateinit var model: CollageModel

  private fun show(count: Int = 4, available: Int = 8, language: String = "en", set: (CollageMaker) -> CollageMaker = { it }) = compose.setContent {
    Window(language = language) {
      val scope = rememberCoroutineScope()
      ports = remember { FakePorts(scope) }
      model = remember { CollageModel(ports, set(CollageMaker.of(photos(1..available, 400, 400), count)!!)) }
      CollagePage(model) {}
    }
  }

  /** One of a row that may be further down: scrolling to it moves only the row. */
  private fun tap(tag: String): SemanticsNodeInteraction = compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)

  /** One of the photos in the row under the collage. */
  private fun choice(index: Int): SemanticsNodeInteraction {
    compose.onNodeWithTag("collage-choices").performScrollTo().performScrollToNode(hasTestTag("collage-choice-$index"))
    return compose.onNodeWithTag("collage-choice-$index")
  }

  @Test
  fun `a selected photo is moved, zoomed, replaced and removed`() {
    show()
    compose.onNodeWithTag("collage-frame-0").assertIsNotSelected().performClick().assertIsSelected()
    val shown = model.maker.chosen[0]
    compose.onNodeWithTag("collage-frame-0").performTouchInput { pinch(center - Offset(10f, 0f), center - Offset(60f, 0f), center + Offset(10f, 0f), center + Offset(60f, 0f)) }
    val zoomed = compose.runOnIdle { model.maker.viewOf(shown) }
    assertTrue("$zoomed", zoomed.zoom > 1.5)
    compose.onNodeWithTag("collage-frame-0").performTouchInput {
      down(center)
      repeat(5) { moveBy(Offset(12f, 0f)) }
      up()
    }
    compose.runOnIdle { assertTrue("the photo follows the finger", model.maker.viewOf(shown).x < zoomed.x) }
    choice(7).performClick()
    compose.runOnIdle { assertEquals(id(8), model.maker.chosen[0]) }
    compose.onNodeWithTag("collage-frame-1").performClick()
    compose.onNodeWithTag("collage-remove").performScrollTo().performClick()
    compose.runOnIdle { assertEquals(3, model.maker.chosen.size) }
  }

  @Test
  fun `every photo is touched where it is seen, in a language read from the right`() {
    show(language = "ar")
    val (page, left, right) = listOf("collage", "collage-frame-0", "collage-frame-1").map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
    val middle = (page.left + page.right) / 2
    assertTrue("$page $left $right", left.right <= middle && right.left >= middle && left.left > page.left && right.right < page.right)
  }

  @Test
  fun `in a turned print the photo follows the finger too, in a language read from the right`() {
    show(language = "ar") { it.withLayout(CollageLayout.Prints).zoom(0, 3.0).select(0) }
    val shown = model.maker.chosen[0]
    val before = model.maker.viewOf(shown)
    compose.onNodeWithTag("collage-frame-0").performTouchInput {
      down(center)
      repeat(5) { moveBy(Offset(12f, 0f)) }
      up()
    }
    compose.runOnIdle { assertTrue(model.maker.viewOf(shown).x < before.x) }
  }

  @Test
  fun `a photo that is not selected does not move`() {
    show { it.zoom(0, 3.0) }
    val before = model.maker
    compose.onNodeWithTag("collage-frame-0").performTouchInput {
      down(center)
      repeat(5) { moveBy(Offset(0f, -20f)) }
      up()
    }
    compose.runOnIdle { assertEquals(before, model.maker) }
  }

  @Test
  fun `TalkBack moves a selected photo`() {
    show { it.zoom(0, 3.0).select(0) }
    val shown = model.maker.chosen[0]
    val before = model.maker.viewOf(shown)
    compose.onNodeWithTag("collage-frame-0").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 40f) }
    compose.runOnIdle { assertTrue(model.maker.viewOf(shown).y > before.y) }
  }

  @Test
  fun `no fewer photos than a collage has, and no more than fit`() {
    show(count = 6)
    choice(7).assertIsNotEnabled()
    compose.runOnIdle { model.change { maker -> generateSequence(maker) { it.remove(0) }.first { !it.canRemove }.select(0) } }
    compose.onNodeWithTag("collage-remove").performScrollTo().assertIsNotEnabled()
  }

  @Test
  fun `the page takes its looks`() {
    show()
    compose.onNodeWithTag("collage-layout-prints").performScrollTo().performClick().assertIsSelected()
    compose.onNodeWithTag("collage-shape-1:1").performScrollTo().performClick()
    // The chips lie in rows of their own: this brings their row up from below.
    compose.onNodeWithTag("collage-spacing").performScrollTo()
    compose.onNodeWithTag("collage-background-2").performScrollTo().performClick().assertIsSelected()
    compose.onNodeWithTag("collage-title").performScrollTo().performTextInput("Iceland".repeat(20))
    compose.runOnIdle {
      val design = model.maker.design
      assertEquals(CollageLayout.Prints to 1.0, design.layout to design.ratio)
      assertEquals(0x18191C to 80, design.background to design.title.length)
    }
  }

  private fun drag(tag: String, x: Float, y: Float) = compose.onNodeWithTag(tag).performTouchInput {
    down(center)
    repeat(10) { moveBy(Offset(x / 10, y / 10)) }
    up()
  }

  @Test
  fun `a line between photos is pulled, by a finger or with TalkBack, and not while a photo is selected`() {
    show { it.withLayout(CollageLayout.Grid1) }
    val line = model.maker.lines.first()
    val before = model.maker.frames
    if (line.axis == CollageAxis.X) drag("collage-line-0", 200f, 0f) else drag("collage-line-0", 0f, 200f)
    val pulled = compose.runOnIdle { model.maker.lines.first().at }
    assertTrue("$pulled", pulled > line.at + .05)
    compose.runOnIdle { assertNotEquals(before, model.maker.frames) }
    compose.onNodeWithTag("collage-line-0").performSemanticsAction(SemanticsActions.SetProgress) { it(line.start.toFloat()) }
    compose.runOnIdle { assertEquals(before, model.maker.frames) }
    compose.onNodeWithTag("collage-frame-0").performClick()
    compose.onNodeWithTag("collage-line-0").assertDoesNotExist()
  }

  @Test
  fun `the title goes where it is dragged, and a tap leads to its words`() {
    show(language = "ar") { it.with(it.design.copy(title = "Iceland")) }
    compose.onNodeWithTag("collage-move-title").performClick()
    compose.onNodeWithTag("collage-title").assertIsFocused()
    compose.onNodeWithTag("collage-title-below").performScrollTo().assertIsSelected()
    drag("collage-move-title", -120f, -300f)
    compose.onNodeWithTag("collage-title-free").assertIsSelected()
    val at = compose.runOnIdle { model.maker.design.titleAt }
    assertTrue("$at", at.x < .45 && at.y < .8)
    compose.onNodeWithTag("collage-move-title").performSemanticsAction(SemanticsActions.ScrollBy) { it(-60f, 0f) }
    compose.runOnIdle { assertTrue(model.maker.design.titleAt.x > at.x) }
  }

  @Test
  fun `the title takes its looks, and any color`() {
    show { it.with(it.design.copy(title = "Iceland")) }
    tap("collage-font-hand").assertIsSelected()
    compose.onNodeWithTag("collage-color-auto").performScrollTo().assertIsSelected()
    tap("collage-color-2").assertIsSelected()
    compose.runOnIdle { assertEquals(CollageFont.Hand to 0xC2410C, model.maker.design.let { it.titleFont to it.titleColor }) }
    tap("collage-color-any").assertIsSelected()
    compose.onNodeWithTag("collage-color-hue").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
    compose.onNodeWithTag("collage-color-saturation").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    compose.onNodeWithTag("collage-color-brightness").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    compose.runOnIdle { assertEquals(0x00FF00, model.maker.design.titleColor) }
    // Black has no hue, but the slider keeps it.
    compose.onNodeWithTag("collage-color-brightness").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
    compose.onNodeWithTag("collage-color-brightness").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    compose.runOnIdle { assertEquals(0x00FF00, model.maker.design.titleColor) }
    tap("collage-color-auto").assertIsSelected()
    compose.onNodeWithTag("collage-color-hue").assertDoesNotExist()
    compose.runOnIdle { assertNull(model.maker.design.titleColor) }
  }

  @Test
  fun `any background starts as one whose hue can be seen`() {
    show()
    tap("collage-background-any").assertIsSelected()
    compose.onNodeWithTag("collage-background-0").assertIsNotSelected()
    compose.runOnIdle { assertTrue(model.maker.design.background !in Collage.backgrounds) }
  }

  @Test
  fun `where it went is said, and that it did not`() {
    show()
    val gate = CompletableDeferred<Unit>()
    ports.onSave = {
      gate.await()
      CollageOutcome.Uploaded
    }
    compose.onNodeWithTag("collage-save").performClick()
    compose.waitUntil(20_000) { ports.saved.size == 1 }
    compose.onNodeWithTag("collage-save").performClick()
    gate.complete(Unit)
    compose.waitUntil(20_000) { model.saving is CollageModel.Saving.Done }
    assertEquals("a second tap does nothing", 1, ports.saved.size)
    compose.onNodeWithText("The collage is in your photos", useUnmergedTree = true).assertExists()
    ports.onSave = { CollageOutcome.Waiting }
    compose.onNodeWithTag("collage-save").performClick()
    compose.waitUntil(20_000) { model.saving == CollageModel.Saving.Done(CollageOutcome.Waiting) }
    compose.onNodeWithText("The collage goes to your photos as soon as your server can be reached.", useUnmergedTree = true).assertExists()
    ports.onSave = { throw AppException(AppError.Quota) }
    compose.onNodeWithTag("collage-save").performClick()
    compose.waitUntil(20_000) { model.saving == CollageModel.Saving.Failed }
    compose.onNodeWithTag("collage-failed").assertExists()
  }

  @Test
  fun `one photo is no collage`() {
    compose.setContent { Window { CollagePage(FakePorts(rememberCoroutineScope()), Route.Collage(photos(1..1))) {} } }
    compose.onNodeWithText("A collage needs at least two photos.").assertExists()
    compose.onNodeWithTag("collage-save").assertDoesNotExist()
  }

  private fun tab(tab: CollageModel.Tab) = compose.onNodeWithTag("collage-tab-${tab.name}").performClick()

  @Test
  fun `a look is for all photos, or for the one that is tapped`() {
    show()
    tab(CollageModel.Tab.Looks)
    compose.onNodeWithTag("collage-line-0").assertDoesNotExist()
    compose.onNodeWithText("A look changes every photo. Tap one to change only that one.").assertExists()
    tap("look-Noir").assertIsSelected()
    compose.onNodeWithTag("collage-frame-1").performClick().assertIsSelected()
    compose.onNodeWithTag("look-Noir").assertIsSelected()
    tap("look-Original").assertIsSelected()
    compose.runOnIdle { assertEquals(listOf(Look.Noir, null), model.maker.chosen.take(2).map { model.looks.of(it).look }) }
    compose.onNodeWithTag("collage-look-all").performClick()
    compose.onNodeWithTag("collage-frame-1").assertIsNotSelected()
    compose.onNodeWithTag("look-strength").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
    compose.runOnIdle { assertEquals(setOf(CollageLook(Look.Noir, 40.0)), model.maker.chosen.map(model.looks::of).toSet()) }
  }

  @Test
  fun `a finger draws over the page, where it is, in a language read from the right`() {
    show(language = "ar") { it.with(it.design.copy(title = "Iceland")).select(0) }
    tab(CollageModel.Tab.Markup)
    compose.onNodeWithTag("collage-frame-0").assertDoesNotExist()
    compose.onNodeWithTag("collage-move-title").assertDoesNotExist()
    compose.onNodeWithTag("markup-undo").assertIsNotEnabled()
    compose.onNodeWithTag("markup-pad").performTouchInput {
      down(percentOffset(.1f, .1f))
      for (i in 1..12) moveTo(percentOffset(.1f + .02f * i, if (i % 2 == 0) .1f else .12f))
      up()
    }
    val pen = compose.runOnIdle { model.drawing.draft.marks.single() }
    assertTrue("${pen.points}", pen.points.first() < .15 && pen.points.filterIndexed { i, _ -> i % 2 == 0 }.max() in 0.3..0.4)
    compose.onNodeWithTag("markup-undo").performClick()
    compose.runOnIdle { assertTrue(model.drawing.draft.marks.isEmpty()) }
    compose.onNodeWithTag("markup-redo").performClick()
    compose.runOnIdle { assertEquals(listOf(pen), model.drawing.draft.marks) }
    tab(CollageModel.Tab.Design)
    compose.onNodeWithTag("markup-pad").assertDoesNotExist()
    compose.runOnIdle { assertEquals("it stays", listOf(pen), model.drawing.draft.marks) }
  }

  @Test
  fun `a sticker is found by its name and put on the page`() {
    show()
    tab(CollageModel.Tab.Markup)
    compose.onNodeWithTag("markup-stickers").performScrollTo().performClick()
    compose.onNodeWithTag("sticker-search").performTextInput("dog face")
    compose.onNodeWithTag("sticker-🐶").performClick()
    compose.runOnIdle { assertEquals("🐶" to listOf("🐶"), model.drawing.draft.selected?.text to ports.markup.stickers.recent) }
    compose.onNodeWithTag("sticker-search").assertDoesNotExist()
  }
}
