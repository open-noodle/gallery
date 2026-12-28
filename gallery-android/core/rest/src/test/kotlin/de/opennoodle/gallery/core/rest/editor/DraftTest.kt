package de.opennoodle.gallery.core.rest.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Undo within the editor, what counts as a change, and the trim's handles. */
class DraftTest {
  private val start = EditDraft()

  @Test
  fun `each change is a step that undo takes back and redo brings again`() {
    var history = EditHistory(start)
    assertFalse(history.canUndo)
    history = history.changed(start.turned(1))
    history = history.changed(history.present.flippedHorizontally())
    assertTrue(history.canUndo)
    history = history.undo()
    assertEquals(start.turned(1), history.present)
    assertTrue(history.canRedo)
    history = history.undo()
    assertEquals(start, history.present)
    assertFalse(history.canUndo)
    history = history.redo().redo()
    assertEquals(start.turned(1).flippedHorizontally(), history.present)
    assertFalse(history.canRedo)
  }

  @Test
  fun `a drag is one step, however many moves it had, and a new change ends what redo had`() {
    var history = EditHistory(start)
    for (exposure in 1..20) history = history.moving(start.copy(adjust = Adjust(exposure = exposure.toDouble())))
    assertTrue("undo works while the finger is still down", history.canUndo)
    history = history.settled()
    assertEquals(1, history.past.size)
    history = history.undo()
    assertEquals(start, history.present)
    history = history.changed(start.turned(3))
    assertFalse(history.canRedo)
    // A drag that came back to where it began is no step.
    history = history.moving(start).moving(start.turned(3)).settled()
    assertEquals(1, history.past.size)
  }

  @Test
  fun `the same as now is no step, and the steps kept are limited`() {
    var history = EditHistory(start).changed(start)
    assertFalse(history.canUndo)
    repeat(EditHistory.LIMIT + 10) { history = history.changed(history.present.turned(1)) }
    assertEquals(EditHistory.LIMIT, history.past.size)
  }

  private fun exposed(value: Int) = start.copy(adjust = Adjust(exposure = value.toDouble()))

  @Test
  fun `any step can be gone back to, and a new one takes the place of what was undone`() {
    var history = EditHistory(start).changed(exposed(10)).changed(exposed(20)).changed(exposed(30))
    assertEquals(listOf(null, 10.0, 20.0, 30.0), history.steps.map { (it as EditStep.Amounted?)?.value })
    history = history.jump(1)
    assertEquals(exposed(10), history.present)
    assertEquals(1, history.position)
    assertEquals("the list stays", 4, history.steps.size)
    assertEquals(history, history.jump(7))
    assertEquals(exposed(30), history.jump(3).present)
    history = history.changed(start.turned(1))
    assertEquals(listOf(null, EditStep.Amounted(Amount.Exposure, 10.0), EditStep.Amounted(Amount.Exposure, 0.0)), history.steps)
    // A finger that is still down ends its step first.
    history = EditHistory(start).moving(exposed(5)).moving(exposed(9)).jump(0)
    assertEquals(start, history.present)
    assertEquals(exposed(9), history.redo().present)
  }

  @Test
  fun `a long history keeps what was opened, and the names of its steps`() {
    var history = EditHistory(start)
    for (i in 1..30) history = history.changed(exposed(i)).changed(exposed(i).turned(1)).changed(start)
    assertEquals(start, history.drafts.first())
    assertEquals(EditHistory.LIMIT + 1, history.drafts.size)
    assertEquals(EditHistory.LIMIT, history.position)
    // Each is named by what came right before it, also the oldest one: from the opened photo it would be two things at once.
    val names = history.steps
    assertEquals(null, names.first())
    for (at in 1..names.lastIndex) {
      val draft = history.drafts[at]
      assertEquals("step $at", if (draft.transform.isNone) EditStep.Amounted(Amount.Exposure, draft.adjust.exposure) else EditStep.Rotated(true), names[at])
    }
    val halved = history.halved()
    assertEquals(start, halved.drafts.first())
    assertEquals(EditHistory.LIMIT / 2 + 1, halved.drafts.size)
    assertEquals(names.takeLast(EditHistory.LIMIT / 2), halved.steps.drop(1))
    var least = history
    repeat(8) { least = least.halved() }
    assertEquals(EditHistory(start), least)
    // The step that follows the opened photo is named by it again.
    assertEquals(listOf(null, EditStep.Amounted(Amount.Exposure, 3.0)), history.jump(0).changed(exposed(3)).steps)
  }

  @Test
  fun `a reset is as the photo was taken, a step of its own, and keeps the video's length`() {
    val edited = EditDraft(TransformEdits(CropBox(0.1, 0.1, 0.9, 0.9), Orientation(2, true)), CropRatio.Square, Adjust(10.0), Trim(1_000, 3_000, 4_000))
    assertEquals(EditDraft(trim = Trim(0, 4_000, 4_000), cleared = true), edited.reset())
    val history = EditHistory(edited).changed(edited.reset()).undo()
    assertEquals(edited, history.present)
  }

  @Test
  fun `a change is what the server would be sent, not how it was reached`() {
    val size = PhotoSize(100, 100)
    val turned = start.turned(1)
    assertTrue(turned.differsFrom(start, size))
    assertFalse(turned.turned(3).differsFrom(start, size))
    // Two mirrors and half a turn are no change.
    assertFalse(start.flippedHorizontally().flippedVertically().turned(2).differsFrom(start, size))
    // A crop smaller than a pixel is no crop.
    assertFalse(start.cropped(CropBox(0.001, 0.0, 1.0, 1.0)).differsFrom(start, size))
    assertTrue(start.cropped(CropBox(0.1, 0.0, 1.0, 1.0)).differsFrom(start, size))
    assertTrue(start.copy(adjust = Adjust(invert = true)).differsFrom(start, size))
    // The shape alone changes nothing on the server.
    assertFalse(start.copy(ratio = CropRatio.Square).differsFrom(start, size))
    // A whole trim is no trim.
    val whole = start.copy(trim = Trim.whole(4_000))
    assertFalse(whole.differsFrom(start.copy(trim = null), size))
    assertTrue(whole.copy(trim = whole.trim!!.startingAt(500)).differsFrom(whole, size))
  }

  @Test
  fun `a look replaces the colours, keeps a negative and the straightening, and a slider ends it`() {
    val level = start.copy(adjust = Adjust(exposure = 30.0, invert = true, straighten = 2.0))
    val film = level.looking(AppliedLook(Look.Film))
    assertEquals(Look.Film.adjust(100.0, invert = true).copy(straighten = 2.0), film.adjust)
    assertEquals(17.0, film.looking(AppliedLook(Look.Film, 50.0)).adjust.fade, 0.0)
    val moved = film.coloured(film.adjust.with(Amount.Fade, 40.0))
    assertEquals(null, moved.look)
    assertEquals(2.0, moved.adjust.straighten, 0.0)
    assertEquals(Adjust(invert = true, straighten = 2.0), film.looking(null).adjust)
    assertTrue(film.looking(null).isOriginal && !film.isOriginal)
  }

  @Test
  fun `straightening follows what is seen, mirrored or not`() {
    val turned = start.straightened(3.14)
    assertEquals(3.1, turned.adjust.straighten, 0.0)
    val mirrored = turned.flippedHorizontally()
    assertEquals(-3.1, mirrored.shownDegrees, 0.0)
    assertEquals(-5.0, mirrored.straightened(5.0).adjust.straighten, 0.0)
    assertEquals(start.flippedHorizontally(), mirrored.straightened(0.0))
  }

  @Test
  fun `the trim's handles keep a second between them and stay within the video`() {
    val trim = Trim.whole(4_000)
    assertEquals(3_000L, trim.startingAt(3_500).startMs)
    assertEquals(0L, trim.startingAt(-10).startMs)
    assertEquals(1_000L, trim.endingAt(200).endMs)
    assertEquals(4_000L, trim.endingAt(9_000).endMs)
    val kept = trim.startingAt(500).endingAt(2_250)
    assertEquals(1_750L, kept.keptMs)
    assertFalse(kept.isWhole)
    assertTrue(kept.whole().isWhole)
  }

  @Test
  fun `what the editor shows survives the process, undo included`() {
    val history = EditHistory(start).changed(start.turned(1).copy(adjust = Adjust(12.5, invert = true), ratio = CropRatio.Tall9x16)).changed(start.looking(AppliedLook(Look.Noir, 60.0)))
    val kept = EditSession.Kept("photo", history)
    assertEquals(kept, EditSession.restore(EditSession.write(kept)!!))
    assertEquals(null, EditSession.restore("{"))
  }
}
