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
  fun `a flipbook has the shape of its first photo`() {
    val colors = listOf(red, green, blue, 0xF0F0EB, 0x181818)
    val shapes = listOf(300 to 400, 300 to 400, 400 to 300, 300 to 400, 300 to 400)
    val drawing = CreationDrawing.of(
      recipe(CreationMake.Flipbook, years = List(5) { 2026 }), shapes.map { (width, height) -> CollageSize(width.toDouble(), height.toDouble()) },
    )!!
    val images = colors.zip(shapes).map { (color, shape) -> picture(shape.first, shape.second, color, lower = 0x808080) }
    val frames = runBlocking { drawing.frames { photo, _ -> images[photo] } }
    assertEquals(List(5) { 600 to 800 }, frames.map { it.width to it.height })
    frames.zip(colors).forEach { (frame, color) ->
      assertTrue("the middle of it", frame.isNear(500.0, 200.0, color))
      assertTrue("its lower half is the lower one", frame.isNear(500.0, 1100.0, 0x808080))
    }
  }

  @Test
  fun `a film shows its first photo, in its shape and with a strip of film in its corner`() {
    for ((width, height) in listOf(300 to 400, 400 to 300)) {
      val photos = List(8) { CreationPhoto(RemoteId(0, it + 1L), 2026, width = width, height = height) }
      val film = CreationPicture(CreationMake.Film, CreationLook.None, photos)
      val drawing = CreationDrawing.of(film, listOf(CollageSize(width.toDouble(), height.toDouble())))!!
      val asked = mutableListOf<Int>()
      val poster = runBlocking {
        drawing.draw(800) { photo, _ ->
          asked += photo
          picture(width, height, red)
        }
      }
      assertEquals(if (width < height) 540 to 960 else 960 to 540, poster.width to poster.height)
      assertEquals(listOf(0), asked)
      fun at(x: Float, y: Float) = poster.getPixel(x.toInt(), y.toInt()).let { listOf(Color.red(it), Color.green(it), Color.blue(it)) }
      val side = 540 * .16f
      val left = poster.width - side * 1.35f
      val top = side * .35f
      for ((x, y) in listOf(.5f to .34f, .25f to .26f)) assertTrue("the strip", at(left + side * x, top + side * y).all { it > 240 })
      val around = at(left + side * .5f, top + side * .1f)
      assertTrue("dark around it: $around", around.all { it < 110 })
      val middle = at(poster.width / 2f, poster.height / 2f)
      assertTrue("nothing asks to be played: $middle", middle[0] > 150 && middle[1] < 80)
    }
  }

  @Test
  fun `needs a shape for every photo`() {
    val collage = recipe(CreationMake.Collage)
    assertNull(CreationDrawing.of(collage, listOf(CollageSize(4.0, 3.0))))
    assertNull(CreationDrawing.of(collage, listOf(CollageSize(4.0, 3.0), CollageSize(0.0, 3.0))))
    assertNull(CreationDrawing.of(recipe(CreationMake.Styled, years = emptyList()), emptyList()))
  }
}
