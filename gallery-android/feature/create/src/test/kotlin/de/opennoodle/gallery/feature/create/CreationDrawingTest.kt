package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** The same cases as the iPhone app's `CreationDrawingTests`. */
@RunWith(AndroidJUnit4::class)
class CreationDrawingTest {
  private val red = 0xC02020
  private val blue = 0x2040C0
  private val green = 0x20A040

  private fun recipe(make: CreationMake, look: CreationLook = CreationLook.None, years: List<Int> = listOf(2014, 2026)) =
    CreationPicture(make, look, years.mapIndexed { index, year -> CreationPhoto(RemoteId(0, index + 1L), year) })

  private fun drawing(picture: CreationPicture, width: Double, height: Double) =
    CreationDrawing.of(picture, picture.photos.map { CollageSize(width, height) })!!

  private fun CreationDrawing.saved(images: List<Bitmap>) = runBlocking { draw(CollageDrawing.savedWidth(ratio)) { photo, _ -> images[photo] } }

  /** At a place of the page. */
  private fun Bitmap.at(x: Double, y: Double): List<Int> {
    val scale = width / Collage.PAGE_WIDTH
    return getPixel((x * scale).toInt(), (y * scale).toInt()).let { listOf(Color.red(it), Color.green(it), Color.blue(it)) }
  }

  private fun Bitmap.isNear(x: Double, y: Double, rgb: Int, within: Int = 6) =
    at(x, y).zip(listOf(Color.red(rgb), Color.green(rgb), Color.blue(rgb))).all { abs(it.first - it.second) <= within }

  @Test
  fun `a single photo keeps its shape and gets the look`() {
    val page = drawing(recipe(CreationMake.Styled, CreationLook.Noir, listOf(2026)), 300.0, 400.0).saved(listOf(picture(300, 400, red, lower = green)))
    assertEquals(2400 to 3200, page.width to page.height)
    val above = page.at(500.0, 100.0)
    val below = page.at(500.0, 1200.0)
    for (color in listOf(above, below)) assertTrue("black and white: $color", color.max() - color.min() <= 4)
    assertTrue("the green half is lighter, and still the lower one", below[0] > above[0] + 20)
  }

  @Test
  fun `a then and now has the year on each photo`() {
    val drawing = drawing(recipe(CreationMake.ThenAndNow), 300.0, 400.0)
    val page = drawing.saved(listOf(picture(300, 400, red), picture(300, 400, blue)))
    assertEquals(3200, page.width)
    val design = drawing.design!!
    Collage.frames(design.layout, 2, design.page).zip(listOf(red, blue)).forEach { (frame, color) ->
      val box = frame.box
      val middle = box.y + box.height - 92 + 34
      assertTrue(page.isNear(box.x + box.width / 2, box.y + 60, color))
      assertTrue("the pill", page.isNear(box.x + 44, middle, 0xFFFFFF))
      assertTrue("and beside it", page.isNear(box.x + 24 + 260, middle, color))
      assertTrue("the year", (44..150).any { page.isNear(box.x + it, middle, 0x18191C, within = 60) })
    }
  }

  @Test
  fun `a strip is on pink`() {
    val image = picture(400, 400, red)
    val page = drawing(recipe(CreationMake.Strip, years = listOf(2026, 2026, 2026)), 400.0, 400.0).saved(listOf(image, image, image))
    assertTrue(page.isNear(6.0, 6.0, 0xF6C9C4))
  }

  @Test
  fun `asks only for the pixels it shows`() {
    val asked = mutableListOf<Int>()
    val image = picture(30, 40, red)
    val small = runBlocking {
      drawing(recipe(CreationMake.Styled, years = listOf(2026)), 3000.0, 4000.0).draw(300) { _, side ->
        asked += side
        image
      }
    }
    assertEquals(300 to 400, small.width to small.height)
    assertEquals(listOf(300), asked)
  }

  @Test
  fun `needs a shape for every photo`() {
    val collage = recipe(CreationMake.Collage)
    assertNull(CreationDrawing.of(collage, listOf(CollageSize(4.0, 3.0))))
    assertNull(CreationDrawing.of(collage, listOf(CollageSize(4.0, 3.0), CollageSize(0.0, 3.0))))
    assertNull(CreationDrawing.of(recipe(CreationMake.Styled, years = emptyList()), emptyList()))
  }
}
