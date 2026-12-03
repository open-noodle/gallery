package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Crop, mirror and turn as the server keeps them, and as the editor holds them (`editor_test.dart` and more). */
class EditsTest {
  private val turn = { a: Int -> EditAction.Rotate(a) }
  private val h = EditAction.Mirror(horizontal = true)
  private val v = EditAction.Mirror(horizontal = false)

  /** What the server does to a point of the photo, one edit after the other: the reference the editor's orientation must equal. */
  private fun applied(actions: List<EditAction>, x: Double, y: Double): Pair<Double, Double> {
    var p = x to y
    for (action in actions) {
      p = when (action) {
        is EditAction.Rotate -> {
          var q = p
          repeat(action.angle / 90) { q = (1 - q.second) to q.first }
          q
        }
        is EditAction.Mirror -> if (action.horizontal) (1 - p.first) to p.second else p.first to (1 - p.second)
        else -> p
      }
    }
    return p
  }

  private val points = listOf(0.0 to 0.0, 1.0 to 0.0, 0.25 to 0.75, 0.9 to 0.1)

  private fun assertSameAs(actions: List<EditAction>, orientation: Orientation) {
    for ((x, y) in points) {
      val (ex, ey) = applied(actions, x, y)
      val (ax, ay) = orientation.shown(x, y)
      assertEquals("$actions at $x,$y", ex, ax, 1e-9)
      assertEquals("$actions at $x,$y", ey, ay, 1e-9)
    }
  }

  /** Every case of `normalizeEdits`: the list comes to one orientation, which shows every point where the list puts it. */
  @Test
  fun `every list of turns and mirrors comes to one orientation that does the same`() {
    val cases = listOf(
      emptyList(), listOf(turn(90)), listOf(turn(180)), listOf(turn(270)), listOf(h), listOf(v),
      listOf(turn(90), h), listOf(turn(90), v), listOf(turn(90), h, v), listOf(turn(180), h), listOf(turn(180), v), listOf(turn(180), h, v),
      listOf(turn(270), h), listOf(turn(270), v), listOf(turn(270), h, v), listOf(h, turn(90)), listOf(h, turn(180)), listOf(h, turn(270)),
      listOf(v, turn(90)), listOf(v, turn(180)), listOf(v, turn(270)), listOf(h, v, turn(90)), listOf(h, v, turn(180)), listOf(h, v, turn(270)),
    )
    assertEquals(24, cases.size)
    for (case in cases) {
      val orientation = TransformEdits.of(case, null)!!.orientation
      assertSameAs(case, orientation)
      // And what is sent for it says the same again.
      assertSameAs(TransformEdits(orientation = orientation).actions(PhotoSize(10, 10)), orientation)
    }
  }

  @Test
  fun `the eight orientations are told apart, and mirrors as the photo is seen follow its turn`() {
    val all = (0..3).flatMap { q -> listOf(Orientation(q, false), Orientation(q, true)) }
    assertEquals(8, all.map { o -> points.map { o.shown(it.first, it.second) } }.toSet().size)
    for (o in all) {
      // A mirror on the screen is the mirror of what is shown.
      for ((x, y) in points) {
        val (sx, sy) = o.shown(x, y)
        assertEquals(1 - sx, o.flippedHorizontally().shown(x, y).first, 1e-9)
        assertEquals(sy, o.flippedHorizontally().shown(x, y).second, 1e-9)
        assertEquals(sx, o.flippedVertically().shown(x, y).first, 1e-9)
        assertEquals(1 - sy, o.flippedVertically().shown(x, y).second, 1e-9)
        val (ux, uy) = o.unedited(sx, sy)
        assertEquals(x, ux, 1e-9)
        assertEquals(y, uy, 1e-9)
      }
      assertEquals(o, o.flippedHorizontally().flippedHorizontally())
      assertEquals(o, o.turned(1).turned(-1))
    }
  }

  @Test
  fun `what is sent is crop first, then the mirror, then the turn, and nothing for an unedited photo`() {
    val size = PhotoSize(8, 8)
    assertEquals(emptyList<EditAction>(), TransformEdits().actions(size))
    val edits = TransformEdits(CropBox(0.125, 0.25, 0.75, 0.75), Orientation(1, mirrored = true))
    assertEquals(listOf(EditAction.Crop(1, 2, 5, 4), h, turn(90)), edits.actions(size))
    // What the three servers were sent and kept (contracts/editor/*/005-edits-save.json).
    assertEquals(edits, TransformEdits.of(listOf(EditAction.Crop(1, 2, 5, 4), h, turn(90)), size))
  }

  @Test
  fun `a crop is whole pixels inside the photo, at least one wide, and the whole photo is no crop`() {
    val size = PhotoSize(4032, 3024)
    assertEquals(EditAction.Crop(0, 0, 4032, 3024), cropOf(CropBox.Whole, size))
    assertEquals(EditAction.Crop(4031, 3023, 1, 1), cropOf(CropBox(1.0, 1.0, 1.0, 1.0), size))
    // Less than a pixel in the middle is still one: the server takes no crop of nothing.
    assertEquals(EditAction.Crop(2016, 1512, 1, 1), cropOf(CropBox(0.5, 0.5, 0.5001, 0.5001), size))
    assertEquals(EditAction.Crop(0, 0, 4032, 3024), cropOf(CropBox(-0.1, -0.1, 1.2, 1.1), size))
    for (box in listOf(CropBox(0.1, 0.2, 0.3, 0.4), CropBox(0.333, 0.0, 0.667, 1.0), CropBox(0.5, 0.5, 1.0, 1.0))) {
      val crop = cropOf(box, size)
      assertTrue(crop.x + crop.width <= size.width && crop.y + crop.height <= size.height)
      // Back and forth comes to the same pixels.
      assertEquals(crop, cropOf(boxOf(crop, size), size))
    }
    assertEquals(emptyList<EditAction>(), TransformEdits(CropBox(0.0, 0.0, 0.99999, 1.0)).actions(size))
  }

  @Test
  fun `the size is the server's, with the sides swapped where the EXIF turns the photo`() {
    assertEquals(PhotoSize(4032, 3024), PhotoSize.of(4032, 3024, null))
    assertEquals(PhotoSize(4032, 3024), PhotoSize.of(4032, 3024, "1"))
    for (turned in listOf("5", "6", "7", "8", "-90", "90")) assertEquals(turned, PhotoSize(3024, 4032), PhotoSize.of(4032, 3024, turned))
    assertNull(PhotoSize.of(null, 3024, null))
    assertNull(PhotoSize.of(0, 3024, null))
  }

  @Test
  fun `an edit of a kind this app does not know is kept away from every write`() {
    val unknown = EditAction.read("adjust", JsonObject(mapOf("exposure" to JsonPrimitive(10))))
    assertEquals(EditAction.Unknown("adjust"), unknown)
    assertEquals(EditAction.Unknown("mirror"), EditAction.read("mirror", JsonObject(mapOf("axis" to JsonPrimitive("diagonal")))))
    assertEquals(EditAction.Unknown("crop"), EditAction.read("crop", JsonObject(mapOf("x" to JsonPrimitive(1)))))
    assertNull(TransformEdits.of(listOf(turn(90), unknown), PhotoSize(4, 4)))
    assertNull(rotated(listOf(unknown), 90))
    assertThrows(IllegalStateException::class.java) { unknown.wire() }
  }

  @Test
  fun `a quick turn keeps the crop and the mirror, and four of them are none`() {
    val crop = EditAction.Crop(1, 2, 3, 4)
    assertEquals(listOf(turn(90)), rotated(emptyList(), 90))
    assertEquals(listOf(crop, h, turn(270)), rotated(listOf(crop, h, turn(180)), 90))
    assertEquals(listOf(crop), rotated(listOf(crop, turn(270)), 90))
    assertEquals(listOf(turn(180)), rotated(listOf(turn(270)), 270))
    var edits = listOf<EditAction>(crop, h)
    repeat(4) { edits = rotated(edits, 90)!! }
    assertEquals(listOf(crop, h), edits)
  }

  /** The web's `mergeRotation` adds to the turn wherever it is listed, which changes a turn listed before a mirror. */
  @Test
  fun `a quick turn of a turn listed before a mirror turns what is seen`() {
    val before = listOf(turn(90), h)
    val after = rotated(before, 90)!!
    for ((x, y) in points) {
      val (ex, ey) = applied(before + turn(90), x, y)
      val (ax, ay) = applied(after, x, y)
      assertEquals(ex, ax, 1e-9)
      assertEquals(ey, ay, 1e-9)
    }
  }
}
