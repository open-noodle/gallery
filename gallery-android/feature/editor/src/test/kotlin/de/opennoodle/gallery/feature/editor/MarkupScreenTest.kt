package de.opennoodle.gallery.feature.editor

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.MarkupColor
import de.opennoodle.gallery.core.rest.editor.MarkupFont
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupRead
import java.io.File
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.math.abs

/** Markup as a finger meets it: what the server holds opens in it, and what is sent is what is seen (`MarkupTests.swift`). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class MarkupScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val ports = FakePorts(FakeCalls(support = AdjustSupport(looks = true, straighten = true), drawing = MarkupRead()))
  private val calls get() = ports.calls
  private val stage = EditorStage(scope, ports)
  private val gallery = EditTools(transforms = true, adjust = true, copies = true)
  private val pen = MarkupMark(MarkupKind.Pen, listOf(.1, .1, .4, .4), "#1d7afc")
  private val words = MarkupMark(MarkupKind.Text, listOf(.5, .5), width = 60.0, text = "Hi", font = MarkupFont.Plain)

  @After fun end() = scope.cancel()

  private val ready get() = stage.opened!!.session.state.value as EditorState.Ready
  private val marks get() = ready.draft.marks

  private fun show(tab: String? = "Markup") {
    stage.open(PHOTO, gallery)
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value is EditorState.Ready }
    compose.waitForIdle()
    if (tab != null) press("tool-$tab")
  }

  /** The tabs, dots and chips lie in rows of their own, which a test does not scroll. */
  private fun press(tag: String) {
    compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitForIdle()
  }

  private fun add(kind: MarkupKind) {
    if (kind != MarkupKind.Text && kind != MarkupKind.Signature) press("markup-shapes")
    press("markup-add-${kind.name}")
  }

  private fun save() {
    press("save")
    compose.waitUntil(10_000) { stage.opened == null }
  }

  private fun assertGone(tag: String) = assertTrue(tag, compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

  private fun finger(act: TouchInjectionScope.() -> Unit) {
    compose.onNodeWithTag("markup-pad").performTouchInput(act)
    compose.waitForIdle()
  }

  private fun TouchInjectionScope.line(from: Float = .35f, to: Float = .65f, lift: Boolean = true) {
    down(percentOffset(from, .5f))
    for (i in 1..12) moveTo(percentOffset(from + (to - from) * i / 12, if (i == 6) .505f else .5f))
    if (lift) up()
  }

  @Test
  fun `what is drawn opens and is no change, and a server without drawings has no Markup`() {
    calls.drawing = MarkupRead(listOf(pen))
    show()
    assertEquals(listOf(pen), marks)
    compose.onNodeWithTag("save").assertIsNotEnabled()
    stage.close()
    calls.drawing = null
    stage.open(PHOTO, gallery)
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value is EditorState.Ready }
    compose.waitForIdle()
    assertGone("tool-Markup")
  }

  /** Sent back without a mark this app cannot draw, that mark would be gone. */
  @Test
  fun `a drawing of a newer server is left alone`() {
    calls.drawing = MarkupRead(listOf(pen), hasUnknown = true)
    show(null)
    assertGone("tool-Markup")
    press("more")
    assertGone("save-copy")
    press("more")
    press("tool-Crop")
    press("rotate-right")
    save()
    assertTrue("${calls.calls}", calls.calls.none { "markup" in it })
  }

  @Test
  fun `a line is drawn, is one step, and is sent with its picture`() {
    show()
    finger { line() }
    assertEquals(MarkupKind.Pen, marks.single().kind)
    val places = MarkupMark.places(marks.single().points)
    assertTrue("$places", places.size > 6 && abs(places.first().y - .5) < .02 && places.last().x > places.first().x + .1)
    press("markup-Highlighter")
    finger { line() }
    press("undo")
    assertEquals(1, marks.size)
    press("undo")
    assertTrue(marks.isEmpty())
    compose.onNodeWithTag("save").assertIsNotEnabled()
    press("redo")
    press("redo")
    save()
    assertEquals(listOf("markup 2"), calls.calls)
    val sent = calls.sent!!
    assertNotNull(sent.highlight)
    assertEquals("as large as the photo", 400, BitmapFactory.decodeByteArray(sent.ink, 0, sent.ink.size).width)
  }

  @Test
  fun `the eraser takes away what it touches, and nothing left removes the drawing`() {
    calls.drawing = MarkupRead(listOf(pen.copy(points = listOf(.2, .5, .8, .5))))
    show()
    press("markup-Eraser")
    finger { click(percentOffset(.5f, .1f)) }
    assertEquals(1, marks.size)
    finger { click(center) }
    assertTrue(marks.isEmpty())
    save()
    assertEquals(listOf("no markup"), calls.calls)
  }

  /** Who puts down a second finger wants something else than a line. */
  @Test
  fun `a second finger takes the line back`() {
    show()
    finger {
      down(0, percentOffset(.4f, .5f))
      moveTo(0, percentOffset(.5f, .5f))
      down(1, percentOffset(.6f, .6f))
      moveTo(0, percentOffset(.55f, .5f))
      up(0)
      up(1)
    }
    assertTrue(marks.isEmpty())
    compose.onNodeWithTag("save").assertIsNotEnabled()
    finger { line() }
    assertEquals(1, marks.size)
  }

  /** Two fingers zoom and move the photo, and what is drawn then lies where it is seen. */
  @Test
  fun `two fingers zoom, and leave what is under them alone`() {
    show()
    add(MarkupKind.Star)
    val made = marks
    val bar = compose.onNodeWithTag("markup-bar").fetchSemanticsNode().boundsInRoot.top
    finger {
      down(0, center - Offset(40f, 0f))
      down(1, center + Offset(40f, 0f))
      for (i in 1..10) {
        moveTo(0, center - Offset(40f + 4 * i, 0f))
        moveTo(1, center + Offset(40f + 4 * i, 0f))
      }
      up(0)
      up(1)
    }
    assertEquals("nothing moved", made, marks)
    assertTrue("the star is larger, so its bar is higher", compose.onNodeWithTag("markup-bar").fetchSemanticsNode().boundsInRoot.top < bar - 20)
    press("markup-Pen")
    finger { line(.3f, .7f) }
    val places = MarkupMark.places(marks.last().points)
    // Four tenths of the pad's width are about half as much of a photo that is twice as large.
    assertTrue("$places", abs(places.first().x - .5 + places.last().x - .5) < .03 && places.last().x - places.first().x in .15..<.3)
  }

  /** The second never hides the first. */
  @Test
  fun `the next thing lies beside the first`() {
    show()
    repeat(3) { add(MarkupKind.Box) }
    assertEquals(3, marks.map { it.points }.toSet().size)
  }

  /** A finger that rests turns what it drew into the shape it looks like. */
  @Test
  fun `a line that rests gets neat`() {
    show()
    finger { line(lift = false) }
    assertTrue(marks.single().points.size > 4)
    compose.mainClock.advanceTimeBy(700)
    compose.waitForIdle()
    assertEquals(4, marks.single().points.size)
    finger { up() }
    assertEquals(MarkupKind.Pen, marks.single().kind)
    press("undo")
    assertTrue("with the line it is one step", marks.isEmpty())
  }

  @Test
  fun `a shape is added, moved, coloured, filled and deleted`() {
    show()
    add(MarkupKind.Box)
    val made = marks.single()
    assertEquals(MarkupKind.Box, made.kind)
    finger {
      down(center)
      moveBy(Offset(30f, 0f))
      moveBy(Offset(30f, 0f))
      up()
    }
    assertTrue(marks.single().points[0] > made.points[0] + .05 && marks.single().points[1] == made.points[1])
    press("undo")
    assertEquals("a move is one step", made, marks.single())
    // Undo lets go of it.
    finger { click(center) }
    press("markup-bar-color")
    press("markup-color-Blue")
    press("markup-filled")
    assertEquals(MarkupColor.Blue.hex to true, marks.single().let { it.color to it.filled })
    press("markup-delete")
    assertTrue(marks.isEmpty())
    assertGone("markup-delete")
  }

  /** The photo is four colours that meet in its middle: enlarged from the right of it, they meet further to the left. */
  @OptIn(ExperimentalRoborazziApi::class)
  @Test
  fun `a magnifier enlarges while a finger moves it, and the same once it rests`() {
    show()
    add(MarkupKind.Magnifier)
    val reach = marks.single().points.let { hypot((it[2] - it[0]) * 400, (it[3] - it[1]) * 300) / 400 }
    val aside = (reach * .4).toFloat()
    fun seen(): Color {
      val file = File.createTempFile("seen", ".png")
      compose.onNodeWithTag("editor-canvas").captureRoboImage(file, RoborazziOptions(taskType = RoborazziTaskType.Record))
      val canvas = BitmapFactory.decodeFile(file.path).also { file.delete() }
      val photo = canvas.width - 48 * compose.density.density
      return Color(canvas.getPixel((canvas.width / 2 - aside / 2 * photo).toInt(), (canvas.height / 2 - reach * .4 * photo).toInt()))
    }
    val left = seen()
    finger {
      down(center)
      for (i in 1..10) moveTo(center + Offset(aside * (width - 48 * density) * i / 10, 0f))
    }
    assertTrue("it moved: ${marks.single().points}", marks.single().points[0] > .5 + aside / 2)
    val held = seen()
    assertTrue("$left and $held", left.red > .6f && held.green > held.red)
    finger { up() }
    assertEquals(held, seen())
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun `a keyboard moves and deletes what is selected`() {
    show()
    add(MarkupKind.Star)
    val made = marks.single().points
    // Without touching it first.
    compose.onNodeWithTag("markup-pad").assertIsFocused()
    compose.onNodeWithTag("markup-pad").performKeyInput { pressKey(Key.DirectionRight) }
    compose.waitForIdle()
    assertTrue(marks.single().points[0] > made[0])
    compose.onNodeWithTag("markup-pad").performKeyInput { pressKey(Key.Delete) }
    compose.waitForIdle()
    assertTrue(marks.isEmpty())
  }

  @Test
  fun `all the typing is one step, and the first letter takes the place of the example`() {
    show()
    add(MarkupKind.Text)
    val example = marks.single().text!!
    assertTrue(example.isNotBlank())
    compose.onNodeWithTag("markup-text").performTextInput("Anna")
    compose.onNodeWithTag("markup-text").performTextInput(" and Ben")
    compose.onNodeWithTag("markup-text").assertTextContains("Anna and Ben")
    assertEquals("Anna and Ben", marks.single().text)
    press("markup-font")
    press("markup-font-Serif")
    assertEquals(MarkupFont.Serif, marks.single().font)
    press("undo")
    assertEquals(MarkupFont.Plain, marks.single().font)
    press("undo")
    assertEquals(example, marks.single().text)
  }

  /** A text nobody can see is not sent, and is no change. */
  @Test
  fun `an empty text is no mark`() {
    show()
    add(MarkupKind.Text)
    compose.onNodeWithTag("save").assertIsEnabled()
    compose.onNodeWithTag("markup-text").performTextReplacement("  ")
    compose.waitForIdle()
    compose.onNodeWithTag("save").assertIsNotEnabled()
    press("tool-Adjust")
    assertTrue(marks.isEmpty())
  }

  @Test
  fun `a signature is drawn once and kept`() {
    show()
    add(MarkupKind.Signature)
    assertTrue(marks.isEmpty())
    compose.onNodeWithTag("signature-pad").performScrollTo().performTouchInput { click(center) }
    compose.waitForIdle()
    compose.onNodeWithTag("signature-use").assertIsNotEnabled()
    press("signature-clear")
    compose.onNodeWithTag("signature-pad").performTouchInput {
      down(percentOffset(.2f, .3f))
      moveTo(percentOffset(.5f, .7f))
      moveTo(percentOffset(.8f, .3f))
      up()
    }
    compose.waitForIdle()
    assertNull(ports.signature)
    press("signature-use")
    assertEquals(1, ports.signature!!.strokes.size)
    assertEquals(ports.signature!!.strokes, marks.single().strokes)
    add(MarkupKind.Signature)
    assertEquals("the next time it is there", 2, marks.size)
    press("markup-sign-again")
    assertEquals(1, marks.size)
    press("signature-cancel")
    compose.onNodeWithTag("markup-Pen").assertExists()
  }

  /** First, so that a colour or crop that comes after is rendered on the new drawing. */
  @Test
  fun `it is sent before the others`() {
    show()
    finger { line() }
    press("tool-Adjust")
    press("invert")
    press("tool-Crop")
    press("rotate-right")
    save()
    assertEquals(listOf("markup", "adjust", "edits"), calls.calls.map { it.substringBefore(' ') })
  }

  /** Writing stands upright, so its picture is another one once the photo is turned. */
  @Test
  fun `a turn draws the writing anew`() {
    calls.drawing = MarkupRead(listOf(words))
    show("Crop")
    press("rotate-right")
    save()
    assertTrue("${calls.calls}", "markup 1" in calls.calls)
  }

  @Test
  fun `a copy has the drawing`() {
    calls.drawing = MarkupRead(listOf(pen))
    show()
    press("more")
    compose.onNodeWithTag("save-copy").assertIsEnabled().performClick()
    compose.waitUntil(10_000) { stage.opened == null }
    assertEquals(listOf("copy [] null with 1 marks"), calls.calls)
  }

  @Test
  fun `a refusal keeps the drawing, and so does the process ending`() {
    show()
    finger { line() }
    calls.refuseSaves = AppError.Bug(IllegalStateException())
    press("save")
    compose.waitUntil(10_000) { ready.error != null }
    assertEquals(1, marks.size)
    val drawn = marks
    val text = stage.save()
    stage.close()
    val again = EditorStage(scope, ports)
    again.restore(text)
    compose.waitUntil(10_000) { again.opened?.session?.state?.value is EditorState.Ready }
    assertEquals(EditorTool.Markup, again.opened!!.tool)
    assertEquals(drawn, (again.opened!!.session.state.value as EditorState.Ready).draft.marks)
  }

  @Test
  fun `a photo only the phone has is drawn on without a server`() {
    ports.online.value = false
    stage.open(HERE)
    compose.setContent { Window { EditorOverlay(stage, {}) } }
    compose.waitUntil(10_000) { stage.opened?.session?.state?.value is EditorState.Ready }
    compose.waitForIdle()
    press("tool-Markup")
    finger { line() }
    save()
    assertEquals(1, ports.phone.added.size)
    assertTrue("nothing goes to the server", calls.calls.isEmpty())
  }
}
