package de.opennoodle.gallery.ui.editing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.rest.editor.MarkupFont
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupPoint
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.core.rest.editor.Orientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64
import kotlin.math.abs

/** The pictures of a drawing that the server lays on the photo, and the drawing on a photo of this phone (`MarkupTests.swift`). */
@RunWith(AndroidJUnit4::class)
class MarkupDrawingTest {
  private val blue = "#1d7afc"
  private val view = MarkupView(400.0, 300.0)

  private fun ink(marks: List<MarkupMark>, view: MarkupView = this.view, layer: MarkupDrawing.Layer = MarkupDrawing.Layer.Ink) =
    MarkupDrawing.picture(marks, view, layer, 400.0)

  private fun Bitmap.at(x: Double, y: Double) = this[(x * width).toInt().coerceAtMost(width - 1), (y * height).toInt().coerceAtMost(height - 1)]

  private fun assertNear(expected: Int, actual: Int, slack: Int = 4) =
    assertTrue("${Integer.toHexString(actual)} for ${Integer.toHexString(expected)}", listOf(0, 8, 16, 24).all { abs((expected ushr it and 255) - (actual ushr it and 255)) <= slack })

  /** The box around everything that is not see-through, as parts of the picture; null without any. */
  private fun covered(picture: Bitmap): Rect? {
    val pixels = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
    val seen = pixels.indices.filter { pixels[it] ushr 24 > 40 }
    if (seen.isEmpty()) return null
    val across = seen.map { it % picture.width }
    val down = seen.map { it / picture.width }
    return Rect(
      across.min() / picture.width.toFloat(), down.min() / picture.height.toFloat(), (across.max() + 1) / picture.width.toFloat(), (down.max() + 1) / picture.height.toFloat(),
    )
  }

  private fun plain(color: Int, width: Int = 400, height: Int = 300) = createBitmap(width, height).apply { eraseColor(color) }

  @Test
  fun `a pen is ink where it was drawn`() {
    val pen = MarkupMark(MarkupKind.Pen, listOf(.1, .2, .4, .2), blue, width = 40.0)
    val made = ink(listOf(pen))
    assertNear(0xff1d7afc.toInt(), made.at(.25, .2))
    assertEquals("y goes down", 0, made.at(.25, .8) ushr 24)
    assertEquals(0, made.at(.8, .2) ushr 24)
    assertNull(covered(ink(listOf(pen), layer = MarkupDrawing.Layer.Highlight)))
    assertTrue(abs((ink(listOf(pen.copy(opacity = 50.0))).at(.25, .2) ushr 24) - 128) <= 2)
  }

  /** Darkens what is under it, and leaves a little of its colour on a dark photo. */
  @Test
  fun `a highlighter is on both layers`() {
    val mark = MarkupMark(MarkupKind.Highlighter, listOf(.1, .5, .9, .5), "#ffd23f", width = 60.0, opacity = 40.0)
    assertTrue(abs((ink(listOf(mark), layer = MarkupDrawing.Layer.Highlight).at(.5, .5) ushr 24) - 102) <= 2)
    assertTrue(abs((ink(listOf(mark)).at(.5, .5) ushr 24) - 51) <= 2)
  }

  @Test
  fun `every kind is drawn in its place, no wider than its lines`() {
    // Lenses and uploaded stickers are more than lines: `LensDrawingTest`.
    for (kind in MarkupKind.entries - MarkupKind.Lens - MarkupKind.Picture) {
      val isText = kind == MarkupKind.Text
      val mark = MarkupMark(
        kind, if (isText) listOf(.5, .5) else if (kind == MarkupKind.Magnifier) listOf(.5, .5, .6, .5) else listOf(.3, .3, .7, .7), width = if (isText) 80.0 else 10.0,
        text = if (isText) "Wedding" else null, font = if (isText) MarkupFont.Plain else null,
        strokes = if (kind == MarkupKind.Signature) listOf(listOf(.0, .0, .5, 1.0, 1.0, .0)) else null,
      )
      val seen = covered(ink(listOf(mark)))
      assertNotNull("$kind", seen)
      val box = MarkupDrawing.canvas(view).box(mark)
      val want = Rect((box.x / 400).toFloat() - .06f, (box.y / 300).toFloat() - .08f, ((box.x + box.width) / 400).toFloat() + .06f, ((box.y + box.height) / 300).toFloat() + .08f)
      assertTrue("$kind: $seen in $want", seen!!.left >= want.left && seen.top >= want.top && seen.right <= want.right && seen.bottom <= want.bottom)
      assertTrue("$kind: $seen", seen.width > .15f && seen.height > .05f)
    }
  }

  @Test
  fun `writing is upright on a turned photo`() {
    val text = MarkupMark(MarkupKind.Text, listOf(.5, .5), width = 80.0, text = "Wedding", font = MarkupFont.Plain)
    val level = covered(ink(listOf(text)))!!
    assertTrue(level.width * 400 > level.height * 300 * 2)
    val turned = covered(ink(listOf(text), MarkupView(400.0, 300.0, 0.0, Orientation(1))))!!
    assertTrue("it stands on the photo that lies", turned.height * 300 > turned.width * 400 * 2)
  }

  @Test
  fun `the pictures are as large as the server takes`() {
    val marks = listOf(MarkupMark(MarkupKind.Pen, listOf(.1, .1, .9, .9)))
    val large = MarkupView(6000.0, 3000.0)
    fun size(file: ByteArray) = BitmapFactory.decodeByteArray(file, 0, file.size).let { it.width to it.height }
    val made = MarkupDrawing.upload(marks, large, 6000)
    assertEquals(marks, made.marks)
    assertNull(made.highlight)
    assertEquals(4096 to 2048, size(made.ink))
    assertEquals("no more than the photo has", 600 to 300, size(MarkupDrawing.upload(marks, large, 600).ink))
    val letters = Base64.getEncoder().encodeToString(made.ink).length
    val less = MarkupDrawing.upload(marks, large, 6000, letters - 1)
    assertEquals(3072 to 1536, size(less.ink))
    assertNotNull(MarkupDrawing.upload(listOf(MarkupMark(MarkupKind.Highlighter, listOf(.1, .1, .9, .9))), large, 400).highlight)
  }

  /** On a photo of this phone it lies where the server would lay it: in the photo's own places, whatever the turns. */
  @Test
  fun `it is laid on the photo before its turns`() {
    val dot = MarkupMark(MarkupKind.Pen, listOf(.25, .25), blue, width = 60.0)
    for (turn in listOf(Orientation.None, Orientation(1), Orientation(0, true), Orientation(3, true))) {
      val made = plain(Color.WHITE)
      MarkupDrawing.lay(listOf(dot), made, 0.0, turn)
      assertNear(0xff1d7afc.toInt(), made.at(.25, .25))
      for ((x, y) in listOf(.75 to .25, .25 to .75, .75 to .75)) assertEquals("$turn", Color.WHITE, made.at(x, y))
      // The photo is straightened before anything is drawn, and the mark follows the place it was drawn on.
      val place = MarkupView(400.0, 300.0, 12.0).toFrame(MarkupPoint(.25, .25))
      val tilted = plain(Color.WHITE)
      MarkupDrawing.lay(listOf(dot), tilted, 12.0, turn)
      assertNear(0xff1d7afc.toInt(), tilted.at(place.x / 400, place.y / 300))
    }
  }

  @Test
  fun `a highlighter leaves writing readable`() {
    val photo = createBitmap(200, 100).apply { setPixels(IntArray(20_000) { if (it % 200 < 100) Color.BLACK else Color.WHITE }, 0, 200, 0, 0, 200, 100) }
    MarkupDrawing.lay(listOf(MarkupMark(MarkupKind.Highlighter, listOf(.0, .5, 1.0, .5), "#ffd23f", width = 300.0, opacity = 40.0)), photo, 0.0, Orientation.None)
    val black = photo.at(.25, .5)
    val white = photo.at(.75, .5)
    assertTrue(Integer.toHexString(black), Color.red(black) < 70)
    assertTrue(Integer.toHexString(white), Color.red(white) > 240 && Color.blue(white) < 200)
  }

  @Test
  fun `a magnifier shows the photo larger`() {
    val photo = createBitmap(100, 100).apply {
      setPixels(IntArray(10_000) { if (abs(it % 100 - 50) < 6 && abs(it / 100 - 50) < 6) Color.WHITE else Color.BLACK }, 0, 100, 0, 0, 100, 100)
    }
    assertEquals(0, Color.red(photo.at(.58, .5)))
    MarkupDrawing.lay(listOf(MarkupMark(MarkupKind.Magnifier, listOf(.5, .5, .8, .5))), photo, 0.0, Orientation.None)
    assertTrue("the square is wider in it", Color.red(photo.at(.58, .5)) > 200)
    assertEquals(0, Color.red(photo.at(.05, .05)))
  }

  /** Nothing odd that a server holds stops the app. */
  @Test
  fun `odd marks are harmless`() {
    val odd = listOf(
      MarkupMark(MarkupKind.Pen, emptyList()), MarkupMark(MarkupKind.Arrow, listOf(.5, .5)), MarkupMark(MarkupKind.Box, listOf(.5, .5, .5, .5), width = 1000.0),
      MarkupMark(MarkupKind.Bubble, listOf(.5, .5, .5, .9)), MarkupMark(MarkupKind.Text, listOf(.5, .5), width = 60.0, text = "", filled = true),
      MarkupMark(MarkupKind.Signature, listOf(.1, .1, .2, .2), strokes = listOf(emptyList(), listOf(.5))), MarkupMark(MarkupKind.Magnifier, listOf(.5, .5)),
      MarkupMark(MarkupKind.Star, listOf(-4.0, -4.0, 5.0, 5.0), "nothing", opacity = 1.0),
    )
    MarkupDrawing.lay(odd, plain(Color.WHITE, 40, 30), 45.0, Orientation(1, true))
    assertTrue(MarkupDrawing.upload(odd, MarkupView(40.0, 30.0), 40).ink.isNotEmpty())
  }

  /** A finger on the turned photo lands on the same part of it as in the picture before its turns. */
  @Test
  fun `a place on the screen is a place of the frame, whatever the turns`() {
    val seen = Rect(100f, 200f, 100f + 600f, 200f + 800f)
    val level = FramePlace(seen, Orientation.None, 0.0, 2f)
    assertEquals(MarkupPoint(0.0, 0.0), level.toFrame(Offset(100f, 200f)))
    assertEquals(MarkupPoint(300.0, 400.0), level.toFrame(Offset(700f, 1000f)))
    val turned = FramePlace(seen, Orientation(1), 0.0, 2f)
    assertEquals(400.0 to 300.0, turned.view.width to turned.view.height)
    assertEquals("clockwise: its top left is at the top right", MarkupPoint(0.0, 0.0), turned.toFrame(Offset(700f, 200f)))
    assertEquals(MarkupPoint(400.0, 0.0), turned.toFrame(Offset(700f, 1000f)))
    assertEquals(MarkupPoint(0.0, 0.0), FramePlace(seen, Orientation(3), 0.0, 2f).toFrame(Offset(100f, 1000f)))
  }

  private fun sticker(size: Double, opacity: Double = 100.0) = MarkupMark(MarkupKind.Text, listOf(.5, .5), width = size, text = "🟦", font = MarkupFont.Plain, opacity = opacity)

  /** The letters of an emoji are not around the middle of their line. */
  @Test
  fun `a sticker is around its middle, in every size`() {
    for (size in listOf(80.0, 300.0)) for (longest in listOf(400.0, 1600.0)) {
      val made = MarkupDrawing.picture(listOf(sticker(size)), view, MarkupDrawing.Layer.Ink, longest)
      val seen = covered(made)!!
      assertTrue("$size $longest: $seen", abs(seen.center.x - .5f) < .02f && abs(seen.center.y - .5f) < .02f)
      val box = MarkupDrawing.canvas(view).box(sticker(size))
      // The font's own picture has a margin around the emoji, the same part of it in every size.
      val parts = seen.width * 400 / box.width to seen.height * 300 / box.height
      assertTrue("$size $longest: $parts", parts.first in .87..0.92 && parts.second in .92..0.97)
      assertTrue(made.at(.5, .5).let { Color.blue(it) > 180 && Color.red(it) < 120 })
    }
  }

  @Test
  fun `a sticker can be seen through, small and large`() {
    for (longest in listOf(400.0, 1600.0)) {
      val made = MarkupDrawing.picture(listOf(sticker(120.0, opacity = 50.0)), view, MarkupDrawing.Layer.Ink, longest)
      assertTrue(abs((made.at(.5, .5) ushr 24) - 128) <= 3)
    }
  }

  @Test
  fun `a device says which emoji it has`() {
    assertTrue(Stickers.has("🐶"))
    assertFalse(Stickers.has("\uDBFF\uDFFD"))
    val here = Stickers.here.flatMap { it.second }
    assertTrue("${here.size}", here.size > 1000 && here.any { it.emoji == "🐶" })
  }
}
