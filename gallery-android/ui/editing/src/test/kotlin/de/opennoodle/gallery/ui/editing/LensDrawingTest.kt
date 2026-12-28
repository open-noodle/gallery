package de.opennoodle.gallery.ui.editing

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.rest.editor.LensArt
import de.opennoodle.gallery.core.rest.editor.LensBend
import de.opennoodle.gallery.core.rest.editor.LensId
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.core.rest.editor.Orientation
import de.opennoodle.gallery.core.rest.editor.StickerCalls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.abs

/** What a lens draws and bends, and the pictures of uploaded stickers (`LensTests.swift`). */
@RunWith(AndroidJUnit4::class)
class LensDrawingTest {
  private val view = MarkupView(400.0, 300.0)
  private val eyes = listOf(.4, .4, .6, .4)

  private fun lens(id: LensId, eyes: List<Double> = this.eyes, opacity: Double = 100.0) =
    MarkupMark(MarkupKind.Lens, eyes, width = 1.0, opacity = opacity, text = if (id.lens.hasText) "14:05" else null, lens = id)

  private fun ink(vararg marks: MarkupMark, view: MarkupView = this.view, layer: MarkupDrawing.Layer = MarkupDrawing.Layer.Ink) =
    MarkupDrawing.picture(marks.toList(), view, layer, 400.0)

  /** White squares and black ones, so that every bend shows. */
  private fun board() = createBitmap(400, 300).apply {
    setPixels(IntArray(120_000) { if ((it % 400 / 10 + it / 400 / 10) % 2 == 0) Color.rgb(230, 230, 230) else Color.rgb(40, 40, 40) }, 0, 400, 0, 0, 400, 300)
  }

  private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

  private fun Bitmap.at(x: Double, y: Double) = this[(x * width).toInt(), (y * height).toInt()]

  /** What is not see-through, in pixels: left, top, right and bottom. */
  private fun covered(picture: Bitmap): List<Int>? {
    val all = picture.pixels()
    val seen = all.indices.filter { all[it] ushr 24 > 40 }
    if (seen.isEmpty()) return null
    return listOf(seen.minOf { it % picture.width }, seen.first() / picture.width, seen.maxOf { it % picture.width } + 1, seen.last() / picture.width + 1)
  }

  private fun png(width: Int, height: Int): ByteArray =
    ByteArrayOutputStream().also { createBitmap(width, height).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

  @Test
  fun `every picture the web draws can be read here`() {
    for (art in LensArt.entries) assertFalse("$art", LensPicture.of(art).isEmpty)
  }

  @Test
  fun `every lens changes the photo`() {
    val photo = board()
    val sample = LensSample(photo, eyes, 60)
    val bare = sample.with(null, "").pixels()
    for (id in LensId.entries) {
      val mark = lens(id)
      val made = board()
      MarkupDrawing.lay(listOf(mark), made, 0.0, Orientation.None)
      assertFalse("$id", made.pixels().contentEquals(photo.pixels()))
      // The layer that darkens is sent only when there is something on it.
      assertEquals("$id", mark.darkens, covered(ink(mark, layer = MarkupDrawing.Layer.Highlight)) != null)
      assertFalse("$id", sample.with(id, "14:05").pixels().contentEquals(bare))
    }
  }

  @Test
  fun `shades are on the eyes, also of a head held askew`() {
    val (left, top, right, bottom) = covered(ink(lens(LensId.Shades)))!!
    assertTrue("$left $top $right $bottom", 160 in left..right && 240 in left..right && 120 in top..bottom && bottom < 210)
    assertTrue(right - left > bottom - top)
    val lying = covered(ink(lens(LensId.Shades, listOf(.5, .3, .5, .6))))!!
    assertTrue("$lying", lying[2] - lying[0] < lying[3] - lying[1])
  }

  @Test
  fun `a fainter lens is fainter`() {
    val whole = ink(lens(LensId.Shades)).at(.4, .41) ushr 24
    val half = ink(lens(LensId.Shades, opacity = 50.0)).at(.4, .41) ushr 24
    assertTrue("$whole $half", whole > 0 && abs(half - whole / 2) <= 3)
  }

  /** Two faces make the photo no darker than one. */
  @Test
  fun `a mood lies once, however many faces`() {
    val one = lens(LensId.Blinds)
    val single = ink(one, layer = MarkupDrawing.Layer.Highlight)
    val both = ink(one, lens(LensId.Blinds, listOf(.7, .4, .8, .4)), layer = MarkupDrawing.Layer.Highlight)
    assertEquals(single.at(.05, .95), both.at(.05, .95))
    assertNotEquals(0, single.at(.05, .95) ushr 24)
  }

  /** Without this the server would keep the photo as it is under a big mouth. */
  @Test
  fun `what it bends is sent with it`() {
    val marks = listOf(MarkupMark(MarkupKind.Pen, listOf(.1, .1)), lens(LensId.BigMouth), lens(LensId.Cat))
    val made = MarkupDrawing.upload(marks, view, 400)
    assertEquals(listOf(true, false, true), made.bends.map { it.isEmpty() })
    assertNull(made.highlight)
    assertEquals(LensBend.of(marks[1], view), made.bends[1])
  }

  @Test
  fun `the time stands upright under the face`() {
    val level = covered(ink(lens(LensId.Time)))!!
    assertTrue("$level", level[2] - level[0] > level[3] - level[1] && level[1] > 120)
    val turned = covered(ink(lens(LensId.Time), view = MarkupView(400.0, 300.0, 0.0, Orientation(1))))!!
    assertTrue("$turned", turned[2] - turned[0] < turned[3] - turned[1])
  }

  /** Without eyes it is worn in the middle, and a face at the edge of a photo is still a whole picture. */
  @Test
  fun `a face to choose by is there for every photo`() {
    for (at in listOf(null, listOf(.01, .01, .1, .01), listOf(.9, .99, .99, .99), listOf(.5, .5, .5, .5))) {
      val made = LensSample(board(), at, 60).with(LensId.Shades, "")
      assertEquals(60, made.width)
      assertTrue("$at", made.pixels().all { it ushr 24 == 255 })
    }
    assertEquals(60, LensSample(createBitmap(3, 9), null, 60).with(LensId.Grin, "").height)
  }

  @Test
  fun `an uploaded sticker is drawn in its shape, and nothing is sent without its picture`() {
    assertTrue(StickerPictures.add(png(80, 40), "wide red"))
    assertFalse(StickerPictures.add(byteArrayOf(1, 2), "nothing"))
    val made = ink(MarkupMark(MarkupKind.Picture, listOf(.5, .5), width = 500.0, picture = "wide red"))
    assertEquals(Color.RED, made.at(.5, .5))
    val (left, top, right, bottom) = covered(made)!!
    assertTrue("$left $top $right $bottom", abs(right - left - 200) < 3 && abs(bottom - top - 100) < 3)
    val gone = MarkupMark(MarkupKind.Picture, listOf(.5, .5), width = 500.0, picture = "not here")
    assertNull(covered(ink(gone)))
    assertThrows(IOException::class.java) { MarkupDrawing.upload(listOf(gone), view, 400) }
  }

  @Test
  fun `a large picture is made small enough for the server`() {
    fun size(file: ByteArray?) = StickerPictures.decoded(file!!, 4000)!!.let { it.width to it.height }
    val plain = OwnStickers.png(png(2000, 1000))!!
    assertEquals(512 to 256, size(plain))
    assertEquals("a small one is not blown up", 60 to 90, size(OwnStickers.png(png(60, 90))))
    assertTrue(size(OwnStickers.png(png(2000, 1000), (plain.size + 2) / 3 * 4 - 4)).first < 512)
    assertNull(OwnStickers.png(byteArrayOf(1, 2, 3)))
  }

  @Test
  fun `own stickers are listed, added and deleted`() = runTest {
    val server = object : StickerCalls {
      var there = listOf("one")
      override suspend fun list() = there
      override suspend fun picture(id: String) = png(40, 20)
      override suspend fun add(png: ByteArray) = "new"
      override suspend fun remove(id: String) {
        there = there - id
      }
    }
    val own = OwnStickers(server)
    assertFalse(own.isKnown)
    own.load()
    assertTrue(own.isKnown)
    assertEquals("new", own.upload(png(900, 300), Dispatchers.Unconfined))
    assertEquals(listOf("new", "one"), own.ids)
    assertNotNull(StickerPictures["new"])
    own.remove("one")
    assertEquals(listOf("new"), own.ids)
    assertEquals(emptyList<String>(), server.there)
    val failed = try {
      own.upload(byteArrayOf(0), Dispatchers.Unconfined)
    } catch (_: OwnStickers.NoPicture) {
      null
    }
    assertNull(failed)
  }
}
