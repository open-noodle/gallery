package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageFont
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CollagePoint
import de.opennoodle.gallery.core.model.create.CollageTitlePlace
import de.opennoodle.gallery.core.model.create.CollageView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** The same cases as the iPhone app's `CollageDrawingTests`. */
@RunWith(AndroidJUnit4::class)
class CollageDrawingTest {
  private val red = 0xC02020
  private val blue = 0x2040C0
  private val green = 0x20A040

  private fun maker(title: String = "", change: (CollageMaker) -> CollageMaker) = change(CollageMaker.of(photos(1..2, 400, 400), title = title)!!)

  private fun draw(maker: CollageMaker, images: Map<RemoteId, Bitmap>) = runBlocking { CollageDrawing.draw(maker) { photo, _ -> images.getValue(photo.id) } }

  private fun allRed(maker: CollageMaker) = draw(maker, maker.chosen.associateWith { picture(400, 400, red) })

  /** At a place of the page. */
  private fun Bitmap.at(x: Double, y: Double): List<Int> {
    val scale = width / Collage.PAGE_WIDTH
    return getPixel((x * scale).toInt(), (y * scale).toInt()).let { listOf(Color.red(it), Color.green(it), Color.blue(it)) }
  }

  private fun Bitmap.isNear(x: Double, y: Double, rgb: Int, within: Int = 6) = at(x, y).zip(listOf(Color.red(rgb), Color.green(rgb), Color.blue(rgb))).all { abs(it.first - it.second) <= within }

  @Test
  fun `the photos are in their frames, the right way up`() {
    val maker = maker { it.withLayout(CollageLayout.Grid1) }
    val page = draw(maker, mapOf(maker.chosen[0] to picture(400, 400, red, lower = green), maker.chosen[1] to picture(400, 400, blue)))
    assertEquals(2560 to 3200, page.width to page.height)
    val (first, second) = maker.frames.map { it.box }
    assertTrue(page.isNear(first.x + first.width / 2, first.y + 60, red))
    assertTrue(page.isNear(first.x + first.width / 2, first.y + first.height - 60, green))
    assertTrue(page.isNear(second.x + second.width / 2, second.y + second.height / 2, blue))
    assertTrue("the gap around the page is the background", page.isNear(4.0, 4.0, 0xFFFFFF))
  }

  @Test
  fun `a view shows its part of the photo`() {
    val maker = maker { it.withLayout(CollageLayout.Grid2).zoom(0, 4.0).drag(0, 0.0, 5_000.0).zoom(1, 4.0).drag(1, 0.0, -5_000.0) }
    val image = picture(400, 400, red, lower = green)
    val page = draw(maker, maker.chosen.associateWith { image })
    for ((index, color) in listOf(red, green).withIndex()) {
      val box = maker.frames[index].box
      assertTrue(page.isNear(box.x + 40, box.y + 40, color) && page.isNear(box.x + box.width - 40, box.y + box.height - 40, color))
    }
  }

  @Test
  fun `corners and circles show the background`() {
    val round = maker { it.withLayout(CollageLayout.Grid1).let { maker -> maker.with(maker.design.copy(corners = 80.0, background = 0xBCD7E6)) } }
    val corner = round.frames[0].box
    val rounded = allRed(round)
    assertTrue(rounded.isNear(corner.x + 6, corner.y + 6, 0xBCD7E6) && rounded.isNear(corner.x + 40, corner.y + 40, red))
    val holes = maker { it.withLayout(CollageLayout.Portholes) }
    val hole = holes.frames[0].box
    val cut = allRed(holes)
    assertTrue(cut.isNear(hole.x + 12, hole.y + 12, 0xFFFFFF) && cut.isNear(hole.x + hole.width / 2, hole.y + 12, red))
  }

  @Test
  fun `prints have white paper with a shadow below them`() {
    val maker = maker { it.withLayout(CollageLayout.Booth).let { maker -> maker.with(maker.design.copy(background = 0xC9D8BD)) } }
    val page = allRed(maker)
    val box = maker.frames[0].box
    val paper = maker.frames[0].paper!!
    val middle = box.x + box.width / 2
    assertTrue("above the first photo", page.isNear(middle, box.y - paper.edge / 2, 0xFFFFFF))
    assertTrue("between the photos", page.isNear(middle, box.y + box.height + paper.edge / 2, 0xFFFFFF))
    val below = page.at(middle, box.y + box.height + paper.bottom + 4).sum()
    val above = page.at(middle, box.y - paper.edge - 4).sum()
    assertTrue("the light comes from above: $below, $above", below < above)
  }

  @Test
  fun `the title is readable in its band, and shrinks to fit`() {
    assertFalse(CollageDrawing.isDark(0xFFFFFF))
    assertTrue(CollageDrawing.isDark(0x18191C))
    assertFalse(CollageDrawing.isDark(0xF6C9C4))
    for ((title, background, ink) in listOf(Triple("Iceland", 0xFFFFFF, 0x18191C), Triple("Iceland ".repeat(12), 0x18191C, 0xFFFFFF))) {
      val maker = maker(title) { it.withLayout(CollageLayout.Grid1).let { maker -> maker.with(maker.design.copy(background = background)) } }
      val page = allRed(maker)
      val box = maker.design.page.titleBox
      val inked = (1..998).filter { x -> generateSequence(box.y) { it + 2 }.takeWhile { it < box.y + box.height }.any { page.isNear(x.toDouble(), it, ink, within = 40) } }
      assertTrue("$title reaches from ${inked.first()} to ${inked.last()}", inked.first() >= box.x - 2 && inked.last() <= box.x + box.width + 2)
      assertTrue("in the middle", abs((inked.first() + inked.last()) / 2.0 - 500) < 6)
    }
  }

  @Test
  fun `a title on the photos is where it was put, in its color, size and font`() {
    for (font in CollageFont.entries) {
      val maker = maker("III") {
        val maker = it.withLayout(CollageLayout.Grid1)
        maker.with(maker.design.copy(titleSize = 180.0, titleFont = font, titleColor = green)).moveTitle(CollagePoint(.3, .25))
      }
      val title = CollageTitle.of(maker.design)!!
      val box = title.box
      assertEquals(180.0, title.size, 0.0)
      assertFalse("dark letters need no shadow", title.hasShadow)
      assertEquals(300.0, box.x + box.width / 2, 1.0)
      assertEquals(maker.design.page.height * .25, box.y + box.height / 2, 1.0)
      val page = allRed(maker)
      val inked = generateSequence(box.y) { it + 3 }.takeWhile { it < box.y + box.height }.any { y ->
        generateSequence(box.x) { it + 1 }.takeWhile { it < box.x + box.width }.any { page.isNear(it, y, green, within = 25) }
      }
      assertTrue("$font", inked)
      assertTrue("nothing under it", page.isNear(300.0, box.y + box.height + 60, red))
    }
  }

  @Test
  fun `light letters on a photo have a shadow, and a band holds the largest ones`() {
    val design = maker("Oslo") { it }.design
    assertEquals(false to 60.0, CollageTitle.of(design)!!.let { it.hasShadow to it.size })
    assertTrue(CollageTitle.of(design.copy(titlePlace = CollageTitlePlace.Free))!!.hasShadow)
    val low = design.copy(titlePlace = CollageTitlePlace.Above, titleSize = 180.0, ratio = 1.5)
    val title = CollageTitle.of(low)!!
    val band = low.page.titleBox
    assertTrue(title.size < 180 && title.box.y >= band.y && title.box.y + title.box.height <= band.y + band.height)
    assertTrue(band.y + band.height < low.page.height / 3)
    assertNull(CollageTitle.of(design.copy(title = "  ")))
  }

  @Test
  fun `slanted photos share no corner, and a centerpiece has a ring of the background`() {
    val slanted = maker { it.withLayout(CollageLayout.Slanted) }
    val leaning = allRed(slanted)
    val first = slanted.frames[0]
    // High pages are cut by lines that lean sideways: one of the lower corners is higher than the other.
    val cut = first.outline!!.filter { it.y < first.box.y + first.box.height - 5 }.maxBy { it.y }
    assertTrue("the corner of its box is not the photo's", leaning.isNear(cut.x.coerceIn(20.0, 980.0), cut.y + 8, 0xFFFFFF))
    assertTrue(leaning.isNear(500.0, first.box.y + 100, red))
    val center = maker { it.withLayout(CollageLayout.Centerpiece).let { maker -> maker.with(maker.design.copy(background = 0xBCD7E6)) } }
    val round = center.frames[1]
    val ring = round.rim!!
    val page = allRed(center)
    val middle = round.box.y + round.box.height / 2
    assertTrue(page.isNear(round.box.x - ring / 2, middle, 0xBCD7E6) && page.isNear(round.box.x + 20, middle, red))
    assertTrue(page.isNear(round.box.x - ring - 20, middle, red))
  }

  @Test
  fun `asks for no more pixels than a frame shows`() {
    val maker = maker { it.withLayout(CollageLayout.Grid1) }
    val frame = maker.frames[0]
    val scale = CollageDrawing.savedWidth(maker.design.ratio) / Collage.PAGE_WIDTH
    val once = CollageDrawing.side(maker.photos[0], frame, CollageView.Start, scale)
    assertEquals(ceil(max(frame.box.width, frame.box.height) * scale).toInt(), once)
    assertTrue(abs(CollageDrawing.side(maker.photos[0], frame, CollageView(.5, .5, 2.0), scale) - 2 * once) <= 1)
    assertEquals(3200 to 1800, CollageDrawing.savedWidth(1.5) to CollageDrawing.savedWidth(9.0 / 16))
  }

  @Test
  fun `a page has a picture in every shape and layout`() {
    for ((_, ratio) in Collage.shapes) for (layout in CollageLayout.entries) {
      val maker = CollageMaker.of(photos(1..5))!!.withLayout(layout).let { it.with(it.design.copy(ratio = ratio)) }
      val page = allRed(maker)
      assertEquals(3200, max(page.width, page.height))
      val last = maker.frames.last().box
      assertTrue("$layout $ratio", page.isNear(last.x + last.width / 2, last.y + last.height / 2, red))
    }
  }
}
