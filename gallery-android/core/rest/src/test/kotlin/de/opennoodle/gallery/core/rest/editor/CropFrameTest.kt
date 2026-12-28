package de.opennoodle.gallery.core.rest.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The crop frame under a finger, as it is seen, in every orientation. */
class CropFrameTest {
  private val size = PhotoSize(4000, 3000)
  private val orientations = (0..3).flatMap { q -> listOf(Orientation(q, false), Orientation(q, true)) }

  private fun inside(frame: Frame, of: CropFrame) {
    assertTrue("$frame", frame.left >= -1e-6 && frame.top >= -1e-6 && frame.right <= of.shownWidth + 1e-6 && frame.bottom <= of.shownHeight + 1e-6)
    assertTrue("$frame", frame.width >= of.minSide - 1e-6 && frame.height >= of.minSide - 1e-6)
  }

  @Test
  fun `a corner follows the finger as it is seen, whatever the turn`() {
    for (o in orientations) {
      val frame = CropFrame(size, o, CropBox.Whole, CropRatio.Free)
      val moved = frame.copy(crop = frame.dragged(frame.frame, Grip.TopLeft, 100.0, 50.0))
      assertEquals("$o", 100.0, moved.frame.left, 1e-6)
      assertEquals("$o", 50.0, moved.frame.top, 1e-6)
      assertEquals("$o", frame.shownWidth, moved.frame.right, 1e-6)
      inside(moved.frame, moved)
    }
  }

  @Test
  fun `the frame stays inside the photo and never becomes smaller than the least`() {
    for (o in orientations) for (grip in Grip.entries) for (ratio in listOf(CropRatio.Free, CropRatio.Square, CropRatio.Wide16x9, CropRatio.Original)) {
      var frame = CropFrame(size, o, CropBox(0.2, 0.2, 0.6, 0.7), CropRatio.Free).shaped(ratio)
      for ((dx, dy) in listOf(-9000.0 to -9000.0, 9000.0 to 9000.0, 9000.0 to -9000.0, -30.0 to 12.0)) {
        frame = frame.copy(crop = frame.dragged(frame.frame, grip, dx, dy))
        inside(frame.frame, frame)
      }
    }
  }

  @Test
  fun `a shape is kept by every corner and side`() {
    for (o in orientations) for (grip in Grip.entries) for (ratio in listOf(CropRatio.Square, CropRatio.Wide16x9, CropRatio.Tall3x4)) {
      var frame = CropFrame(size, o, CropBox(0.3, 0.3, 0.6, 0.6), CropRatio.Free).shaped(ratio)
      for ((dx, dy) in listOf(200.0 to 40.0, -500.0 to -80.0, 3000.0 to 3000.0, -3000.0 to 10.0)) {
        frame = frame.copy(crop = frame.dragged(frame.frame, grip, dx, dy))
        val shown = frame.frame
        assertEquals("$o $grip $ratio", ratio.value(0.0)!!, shown.width / shown.height, 1e-6)
      }
    }
  }

  @Test
  fun `a held shape follows the larger of the finger's two movements`() {
    val square = CropFrame(size, Orientation.None, CropBox(0.25, 0.25, 0.5, 0.5), CropRatio.Free).shaped(CropRatio.Square)
    val start = square.frame
    val down = square.copy(crop = square.dragged(start, Grip.BottomRight, 0.0, 400.0)).frame
    assertEquals(start.width + 400, down.width, 1e-6)
    assertEquals(start.left, down.left, 1e-6)
    val across = square.copy(crop = square.dragged(start, Grip.BottomRight, 300.0, 10.0)).frame
    assertEquals(start.height + 300, across.height, 1e-6)
  }

  @Test
  fun `the whole frame moves and stops at the edges, keeping its size`() {
    val frame = CropFrame(size, Orientation.None, CropBox(0.25, 0.25, 0.5, 0.5), CropRatio.Free)
    val moved = frame.copy(crop = frame.dragged(frame.frame, Grip.Whole, 10_000.0, -10_000.0)).frame
    assertEquals(4000.0, moved.right, 1e-6)
    assertEquals(0.0, moved.top, 1e-6)
    assertEquals(1000.0, moved.width, 1e-6)
    assertEquals(750.0, moved.height, 1e-6)
  }

  @Test
  fun `a chosen shape is the largest of it around the same middle, within the photo`() {
    val square = CropFrame(size, Orientation.None, CropBox.Whole, CropRatio.Free).shaped(CropRatio.Square).frame
    assertEquals(3000.0, square.width, 1e-6)
    assertEquals(3000.0, square.height, 1e-6)
    assertEquals(500.0, square.left, 1e-6)
    val original = CropFrame(size, Orientation(1), CropBox.Whole, CropRatio.Free).shaped(CropRatio.Original).frame
    assertEquals(3000.0 / 4000.0, original.width / original.height, 1e-6)
    // A small frame in a corner keeps its middle and its longer side.
    val corner = CropFrame(size, Orientation.None, CropBox(0.9, 0.9, 1.0, 1.0), CropRatio.Free).shaped(CropRatio.Wide16x9).frame
    assertEquals(4000.0, corner.right, 1e-6)
    assertEquals(2850.0, corner.centerY, 1e-6)
    assertEquals(400.0, corner.width, 1e-6)
    // One that would leave the photo is moved into it.
    val tall = CropFrame(size, Orientation.None, CropBox(0.9, 0.0, 1.0, 1.0), CropRatio.Free).shaped(CropRatio.Square).frame
    assertEquals(4000.0, tall.right, 1e-6)
    assertEquals(3000.0, tall.width, 1e-6)
  }

  @Test
  fun `a turn turns the chosen shape too`() {
    assertEquals(CropRatio.Tall9x16, CropRatio.Wide16x9.turned)
    assertEquals(CropRatio.Wide3x2, CropRatio.Tall2x3.turned)
    assertEquals(CropRatio.Square, CropRatio.Square.turned)
    assertEquals(CropRatio.Free, CropRatio.Free.turned)
    assertEquals(CropRatio.Tall9x16, EditDraft(ratio = CropRatio.Wide16x9).turned(1).ratio)
    assertEquals(CropRatio.Wide16x9, EditDraft(ratio = CropRatio.Wide16x9).turned(2).ratio)
  }

  @Test
  fun `a photo smaller than the least side can still be cropped to itself`() {
    val tiny = CropFrame(PhotoSize(8, 8), Orientation.None, CropBox.Whole, CropRatio.Free)
    assertEquals(8.0, tiny.minSide, 0.0)
    val dragged = tiny.copy(crop = tiny.dragged(tiny.frame, Grip.Right, -100.0, 0.0)).frame
    assertEquals(8.0, dragged.width, 1e-6)
  }

  @Test
  fun `a drawn box goes from where the finger came down to where it is, whichever way, and stays on the photo`() {
    val frame = CropFrame(PhotoSize(400, 300), Orientation(), CropBox.Whole, CropRatio.Free)
    fun drawn(x1: Int, y1: Int, x2: Int, y2: Int) = frame.drawn(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble(), 40.0)
    assertEquals(CropBox(0.25, 0.1, 0.75, 0.5), drawn(100, 30, 300, 150))
    assertEquals(CropBox(0.25, 0.1, 0.75, 0.5), drawn(300, 150, 100, 30))
    assertEquals("past the edge", CropBox(0.5, 0.5, 1.0, 1.0), drawn(200, 150, 900, 900))
    val least = drawn(399, 10, 400, 11)
    assertEquals(0.1, least.width, 1e-9)
    assertEquals(1.0, least.right, 1e-9)
    // Drawn on the photo as it is seen, kept on it as it was taken.
    val turned = CropFrame(PhotoSize(400, 300), Orientation(1), CropBox.Whole, CropRatio.Free)
    assertEquals(turned.with(Frame(30.0, 100.0, 150.0, 300.0)), turned.drawn(30.0, 100.0, 150.0, 300.0, 40.0))
  }
}
