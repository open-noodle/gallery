package de.opennoodle.gallery.core.rest.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The same as `MarkupDraftTests` of the iPhone app, with the steps in the editor's own history. */
class MarkupDraftTest {
  private val plain = MarkupCanvas(MarkupView(600.0, 400.0)) { text, _, size -> text.length * size / 2 }
  private val whole = MarkupBox(0.0, 0.0, 600.0, 400.0)
  private fun turned(width: (Double) -> Double) = MarkupCanvas(MarkupView(600.0, 400.0, rotation = 90)) { _, _, size -> width(size) }

  private fun p(x: Double, y: Double) = MarkupPoint(x, y)
  private fun p(x: Int, y: Int) = MarkupPoint(x.toDouble(), y.toDouble())

  /** As the editor does it: the drawing goes into the history, and what the history shows is drawn on. */
  private class Pad(marks: List<MarkupMark> = emptyList()) {
    var draft = MarkupDraft(marks)
    var history = EditHistory(EditDraft(marks = marks))
    val marks get() = history.present.marks

    fun go(change: MarkupDraft.() -> MarkupDraft) {
      draft = draft.showing(marks).change()
      history = history.drawn(draft.marks, draft.isOpen)
    }

    fun undo() { history = history.undo(); draft = draft.showing(marks) }
    fun redo() { history = history.redo(); draft = draft.showing(marks) }
  }

  private fun Pad.drew(vararg points: MarkupPoint, on: MarkupCanvas = plain) {
    go { press(points[0], 8.0, 18.0, on) }
    for (point in points.drop(1)) go { drag(point, 8.0, on) }
    go { release() }
  }

  private fun MarkupMark.thousandths() = points.map { (it * 1000).roundToInt() }

  @Test
  fun `a line keeps the tool's colour, thickness and opacity`() {
    val pad = Pad()
    pad.go { choose(MarkupTool.Highlighter).setColor("#112233").setWidth(40.0) }
    pad.drew(p(60, 40), p(300, 200))
    assertEquals(listOf(MarkupMark(MarkupKind.Highlighter, listOf(.1, .1, .5, .5), "#112233", 40.0, 45.0)), pad.marks)
    pad.go { choose(MarkupTool.Pen) }
    assertEquals(6.0, pad.draft.shownWidth, 0.0)
    assertEquals("a tool is no step", 1, pad.history.past.size)
  }

  @Test
  fun `a tap is a dot, and tiny moves are left out`() {
    val pad = Pad()
    pad.drew(p(60, 40), p(61, 41))
    assertEquals(listOf(listOf(.1, .1)), pad.marks.map { it.points })
  }

  @Test
  fun `a second finger takes the line back`() {
    val pad = Pad()
    pad.go { press(p(60, 40), 8.0, 18.0, plain) }
    pad.go { drag(p(200, 100), 8.0, plain) }
    pad.go { cancel() }
    assertTrue(pad.marks.isEmpty())
    // The finger that is still down draws nothing more.
    pad.go { drag(p(300, 100), 8.0, plain).release() }
    assertTrue(pad.marks.isEmpty())
    assertFalse(pad.history.canUndo)
  }

  @Test
  fun `undo under a finger ends the line`() {
    val pad = Pad(listOf(MarkupMark(MarkupKind.Box, listOf(.2, .2, .4, .4))))
    pad.go { press(p(60, 40), 8.0, 18.0, plain) }
    pad.undo()
    pad.go { drag(p(200, 100), 8.0, plain).release() }
    assertEquals(listOf(MarkupKind.Box), pad.marks.map { it.kind })
  }

  @Test
  fun `the ruler draws straight, in steps of 15 degrees`() {
    val pad = Pad()
    pad.go { toggleRuler() }
    pad.drew(p(100, 100), p(150, 180), p(200, 104))
    val (_, end) = MarkupMark.places(pad.marks.single().points).map(plain.view::toFrame)
    assertEquals(100.0, end.y, .01)
    assertEquals(200.08, end.x, .01)
    pad.go { choose(MarkupTool.Eraser) }
    assertFalse(pad.draft.isRuler)
    pad.go { toggleRuler() }
    assertEquals(MarkupTool.Pen, pad.draft.tool)
  }

  @Test
  fun `a line that rests becomes the shape it looks like`() {
    val circle = List(25) { p(200 + 80 * cos(it / 12.0 * PI), 150 + 60 * sin(it / 12.0 * PI)) }
    for ((tool, kind) in listOf(MarkupTool.Pen to MarkupKind.Oval, MarkupTool.Highlighter to MarkupKind.Highlighter)) {
      val pad = Pad()
      pad.go { choose(tool).press(circle[0], 8.0, 18.0, plain) }
      for (point in circle.drop(1)) pad.go { drag(point, 8.0, plain) }
      assertEquals(25, pad.draft.growing)
      pad.go { neatened(plain) }
      // What comes after it does not spoil it.
      pad.go { drag(p(200, 90), 8.0, plain) }
      assertEquals(if (tool == MarkupTool.Pen) null else 26, pad.draft.growing)
      pad.go { release() }
      assertEquals(listOf(kind), pad.marks.map { it.kind })
      assertEquals(1, pad.history.past.size)
    }
  }

  @Test
  fun `the eraser takes whole marks, and one swipe is one step`() {
    val pad = Pad(listOf(.1, .5, .9).map { MarkupMark(MarkupKind.Line, listOf(it, .1, it, .9)) })
    pad.go { choose(MarkupTool.Eraser) }
    pad.drew(p(60, 200), p(200, 200), p(300, 200))
    assertEquals(listOf(listOf(.9, .1, .9, .9)), pad.marks.map { it.points })
    pad.undo()
    assertEquals(3, pad.marks.size)
    assertFalse(pad.history.canUndo)
    pad.redo()
    assertEquals(1, pad.marks.size)
  }

  @Test
  fun `what is added lies in the middle of the crop and is selected`() {
    val crop = MarkupBox(300.0, 0.0, 300.0, 200.0)
    for (kind in MarkupDraft.ADDED - MarkupKind.Signature) {
      val pad = Pad()
      pad.go { add(kind, crop, plain, text = "Hello") }
      assertEquals(kind, pad.draft.selected?.kind)
      val box = plain.box(pad.marks.last())
      assertEquals("$kind", 450.0, box.x + box.width / 2, .1)
      assertEquals("$kind", 100.0, box.y + box.height / 2, .1)
      if (kind == MarkupKind.Text) assertEquals(40.0, pad.marks.first().width, 0.0)
      if (kind == MarkupKind.Magnifier) assertEquals("#ffffff", pad.marks.first().color)
    }
  }

  @Test
  fun `what is added next lies beside what is there`() {
    val pad = Pad()
    val crop = MarkupBox(300.0, 0.0, 300.0, 200.0)
    for (kind in MarkupDraft.ADDED - MarkupKind.Signature) pad.go { add(kind, crop, plain, text = "Hello") }
    val middles = pad.marks.map { plain.box(it) }.map { MarkupPoint(it.x + it.width / 2, it.y + it.height / 2) }
    assertEquals(462.0, middles[1].x, .1)
    assertEquals(130.0, middles[1].y, .1)
    for ((i, one) in middles.withIndex()) for (other in middles.drop(i + 1)) assertTrue("$one $other", one.distance(other) > 9)
  }

  @Test
  fun `what is added to a turned photo is upright`() {
    val pad = Pad()
    val canvas = turned { it }
    pad.go { add(MarkupKind.Bubble, whole, canvas) }
    val box = canvas.box(pad.marks[0])
    // As wide on screen as it is high in the frame.
    assertEquals(200.0, box.height, .1)
    assertEquals(144.0, box.width, .1)
    pad.go { add(MarkupKind.Arrow, whole, canvas) }
    val (from, to) = MarkupMark.places(pad.marks[1].points).map(canvas.view::toFrame)
    // A quarter turn clockwise shows (x, y) at (-y, x): up to the right.
    assertTrue(-(to.y - from.y) > 0 && to.x - from.x < 0)
  }

  @Test
  fun `a signature is made once and keeps its shape`() {
    val pad = Pad()
    pad.go { add(MarkupKind.Signature, whole, plain) }
    assertTrue(pad.draft.isSigning && pad.marks.isEmpty())
    assertNull(Signature.drawn(emptyList()))
    assertNull(Signature.drawn(listOf(listOf(p(4, 4)))))
    val signature = Signature.drawn(listOf(listOf(p(10, 20), p(110, 70)), listOf(p(60, 45))))!!
    assertEquals(Signature(listOf(listOf(.0, .0, 1.0, 1.0), listOf(.5, .5)), 2.0), signature)
    pad.go { add(MarkupKind.Signature, whole, plain, signature = signature) }
    assertFalse(pad.draft.isSigning)
    val box = plain.box(pad.marks[0])
    assertEquals(240.0, box.width, .1)
    assertEquals(120.0, box.height, .1)
    pad.go { signAgain() }
    assertTrue(pad.marks.isEmpty() && pad.draft.isSigning)
  }

  @Test
  fun `a mark is moved, and pulled by its handles`() {
    val pad = Pad(listOf(MarkupMark(MarkupKind.Box, listOf(.2, .2, .4, .4))))
    pad.go { choose(MarkupTool.Select) }
    pad.drew(p(180, 120), p(240, 160))
    assertEquals(listOf(300, 300, 500, 500), pad.marks[0].thousandths())
    assertEquals(listOf(180 to 120, 300 to 200), pad.draft.handles(plain).map { it.place.x.roundToInt() to it.place.y.roundToInt() })
    pad.drew(p(302, 203), p(420, 280))
    assertEquals(listOf(300, 300, 700, 700), pad.marks[0].thousandths())
    // Past the other corner it stops.
    pad.drew(p(180, 120), p(600, 400))
    assertEquals(4.0, plain.box(pad.marks[0]).width, .01)
    pad.drew(p(20, 20))
    assertNull(pad.draft.selected)
    assertTrue(pad.draft.handles(plain).isEmpty())
    repeat(3) { pad.undo() }
    assertEquals(listOf(.2, .2, .4, .4), pad.marks[0].points)
    assertFalse(pad.history.canUndo)
  }

  @Test
  fun `the ends of an arrow and the edge of a magnifier are handles`() {
    val pad = Pad(listOf(MarkupMark(MarkupKind.Arrow, listOf(.1, .1, .5, .5)), MarkupMark(MarkupKind.Magnifier, listOf(.7, .7, .8, .7))))
    pad.go { choose(MarkupTool.Select) }
    pad.drew(p(180, 120))
    assertEquals(listOf(0, 1), pad.draft.handles(plain).map { it.index })
    pad.drew(p(60, 40), p(60, 200))
    assertEquals(listOf(.1, .5, .5, .5), pad.marks[0].points)
    pad.drew(p(420, 280))
    assertEquals(listOf(1), pad.draft.handles(plain).map { it.index })
    pad.drew(p(480, 280), p(540, 280))
    assertEquals(listOf(.7, .7, .9, .7), pad.marks[1].points)
  }

  @Test
  fun `a slider is one step, and a text without a word is none`() {
    val pad = Pad()
    pad.go { add(MarkupKind.Text, whole, plain, text = "Your text") }
    for (width in listOf(50.0, 60.0, 70.0)) pad.go { setWidth(width, isDone = false) }
    pad.go { setWidth(70.0) }
    pad.undo()
    assertEquals(80.0, pad.marks[0].width, 0.0)
    pad.redo()
    assertEquals(70.0, pad.marks[0].width, 0.0)
    // Going back lets go of the selection.
    assertNull(pad.draft.selected)
    pad.drew(p(300, 200))
    for (text in listOf("H", "Hi")) pad.go { setText(text) }
    pad.go { finishText() }
    pad.go { setText("  \n") }
    assertTrue("nothing to see is not sent", pad.history.present.seenMarks.isEmpty())
    pad.go { choose(MarkupTool.Pen) }
    assertTrue(pad.marks.isEmpty())
    pad.undo()
    assertEquals("Hi", pad.marks[0].text)
    pad.undo()
    assertEquals("the word is one step", "Your text", pad.marks[0].text)
  }

  @Test
  fun `adding after a text without a word selects what was added`() {
    val pad = Pad()
    pad.go { add(MarkupKind.Text, whole, plain, text = "Your text") }
    pad.go { setText("") }
    pad.go { add(MarkupKind.Star, whole, plain) }
    assertEquals(listOf(MarkupKind.Star), pad.marks.map { it.kind })
    assertEquals(MarkupKind.Star, pad.draft.selected?.kind)
  }

  @Test
  fun `a nudge moves as the screen shows it`() {
    val pad = Pad(listOf(MarkupMark(MarkupKind.Box, listOf(.2, .2, .4, .4))))
    val canvas = turned { 0.0 }
    pad.go { choose(MarkupTool.Select) }
    pad.drew(p(180, 120), on = canvas)
    pad.go { nudge(40.0, 0.0, canvas) }
    // To the right on screen is up in a frame that is turned a quarter clockwise.
    assertEquals(listOf(200, 100, 400, 300), pad.marks[0].thousandths())
  }

  @Test
  fun `a long line keeps every other place`() {
    val full = List(4000) { it.toDouble() }
    assertEquals(2002, MarkupMark.extended(full, p(1, 2)).size)
    assertEquals(listOf(1.0, 2.0, 3.0, 4.0), MarkupMark.extended(listOf(1.0, 2.0), p(3, 4)))
  }

  @Test
  fun `only a drawing that a turn moves is drawn anew`() {
    val drawn = EditDraft(marks = listOf(MarkupMark(MarkupKind.Text, listOf(.5, .5), text = "Hi")))
    assertFalse(drawn.drawsAnew(drawn))
    assertFalse(drawn.copy(adjust = Adjust(exposure = 20.0)).drawsAnew(drawn))
    assertTrue(drawn.turned(1).drawsAnew(drawn))
    assertTrue(drawn.straightened(3.0).drawsAnew(drawn))
    assertFalse(EditDraft().turned(1).drawsAnew(EditDraft()))
    assertTrue(EditDraft().drawsAnew(drawn))
  }

  @Test
  fun `the crop is where the mirrored frame has it`() {
    val draft = EditDraft().cropped(CropBox(.0, .25, .5, 1.0)).flippedHorizontally()
    val kept = draft.keptOf(draft.markupView(600.0, 400.0))
    assertEquals(MarkupBox(300.0, 100.0, 300.0, 300.0), kept)
  }

  @Test
  fun `a drawing survives the process, and a very large one keeps its newest steps`() {
    val line = MarkupMark(MarkupKind.Pen, List(2000) { it / 2000.0 })
    var history = EditHistory(EditDraft())
    repeat(10) { n -> history = history.drawn(List(n + 1) { line.copy(width = it + 1.0) }, isOpen = false) }
    val text = EditSession.write(EditSession.Kept("photo", history))!!
    assertTrue("${text.length}", text.length <= 200_000)
    val kept = EditSession.restore(text)!!.history
    assertEquals(history.present, kept.present)
    assertTrue(kept.past.size < history.past.size)
    assertNull("too much to keep at all", EditSession.write(EditSession.Kept("photo", EditHistory(EditDraft(marks = List(60) { line })))))
  }
}
