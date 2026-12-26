package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.create.Film
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** The same cases as the iPhone app's `FilmDrawingTests`. */
@RunWith(AndroidJUnit4::class)
class FilmDrawingTest {
  private val red = 0xC02020
  private val blue = 0x2040C0

  /** From the top left, as shares of the picture: red, green, blue and alpha. */
  private fun Bitmap.at(x: Double, y: Double): List<Int> {
    val dot = getPixel((x * width).toInt().coerceAtMost(width - 1), (y * height).toInt().coerceAtMost(height - 1))
    return listOf(Color.red(dot), Color.green(dot), Color.blue(dot), Color.alpha(dot))
  }

  private fun Bitmap.isNear(x: Double, y: Double, rgb: Int) = at(x, y).zip(listOf(Color.red(rgb), Color.green(rgb), Color.blue(rgb))).all { abs(it.first - it.second) <= 8 }

  /** Each of [parts] is drawn over the last. */
  private fun film(frames: List<Bitmap?>, time: Double, still: Set<Int> = emptySet(), parts: List<List<FilmDrawing.Layer>> = listOf(FilmDrawing.Layer.entries)): Bitmap {
    val page = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
    for (layers in parts) FilmDrawing.draw(Canvas(page), Film(frames.size, 3.0), frames, null, time, 480f, 270f, still, layers)
    return page
  }

  @Test
  fun `a photo fills the frame the right way up, or is whole over its blur`() {
    val wide = FilmDrawing.frame(picture(400, 300, red, lower = blue), Film.Shape.Landscape)
    assertEquals(960 to 540, wide.width to wide.height)
    assertTrue(wide.isNear(.01, .1, red) && wide.isNear(.99, .9, blue))
    val tall = FilmDrawing.frame(picture(300, 600, red, lower = blue), Film.Shape.Landscape)
    assertTrue("all of it", tall.isNear(.5, .05, red) && tall.isNear(.5, .95, blue))
    // Beside it a darker one of itself, without an edge between its colors.
    val side = tall.at(.05, .1)
    assertTrue("$side", side[0] in 0x51..0xA7 && side[2] < 0x60)
    val middle = tall.at(.05, .5)
    assertTrue("$middle", middle[0] in 0x31..0x8F && middle[2] in 0x31..0x8F)
  }

  @Test
  fun `photos fade into each other and the film ends in black`() {
    val frames = listOf(picture(96, 54, red), picture(96, 54, blue), null)
    assertTrue(film(frames, 1.0).isNear(.5, .5, red) && film(frames, 4.0).isNear(.5, .5, blue))
    val between = film(frames, 3.0).at(.5, .5)
    assertTrue("$between", abs(between[0] - 0x70) < 10 && abs(between[2] - 0x70) < 10)
    assertTrue("one that is not here yet", film(frames, 7.0).isNear(.5, .5, 0))
    assertTrue(film(listOf(picture(96, 54, red)), 3.0).isNear(.5, .5, 0))
  }

  @Test
  fun `in layers it looks the same, and a video does not zoom`() {
    val frames = listOf(picture(96, 54, red, lower = blue), picture(96, 54, blue))
    for (time in listOf(1.0, 2.95, 5.7)) {
      val whole = film(frames, time)
      val layers = film(frames, time, parts = FilmDrawing.Layer.entries.map(::listOf))
      for (y in listOf(.3, .8)) assertEquals("$time", whole.at(.5, y), layers.at(.5, y))
    }
    assertTrue("the next photo is not on it yet", film(frames, 2.95, parts = listOf(listOf(FilmDrawing.Layer.Lower))).isNear(.5, .3, red))
    // Its colors change at a fifth: what zooms moves that up.
    val picture = picture(320, 180, blue).also { Canvas(it).drawRect(0f, 0f, 320f, 36f, android.graphics.Paint().apply { color = Color.rgb(0xC0, 0x20, 0x20) }) }
    val photos = List(3) { picture }
    assertTrue(film(photos, 3.3).isNear(.5, .188, blue) && film(photos, 3.3, still = setOf(1)).isNear(.5, .188, red))
  }

  @Test
  fun `a title is white, in the middle, and never wider than the film`() {
    val texts = listOf(
      "Iceland", "Iceland in June ".repeat(5), "Donaudampfschifffahrtsgesellschaftskapitän",
      "冰岛的夏天和漫长的白昼与午夜太阳",
    )
    for (shape in Film.Shape.entries) for (text in texts) {
      val title = FilmDrawing.title(text, shape, .25)
      assertEquals(shape.size.width / 4 to shape.size.height / 4, title.width.toDouble() to title.height.toDouble())
      val white = buildList {
        for (x in 0 until title.width step 2) for (y in 0 until title.height step 2) {
          val at = x / title.width.toDouble() to y / title.height.toDouble()
          if (title.at(at.first, at.second)[0] > 200) add(at)
        }
      }
      val left = white.minOf { it.first }
      val right = white.maxOf { it.first }
      val top = white.minOf { it.second }
      val bottom = white.maxOf { it.second }
      assertTrue("$shape $text: $left to $right", left >= .07 && right <= .93 && right > left)
      assertTrue("$shape $text: $left to $right, $top to $bottom", abs((left + right) / 2 - .5) < .03 && abs((top + bottom) / 2 - .5) < .06)
      val middle = title.at(.02, .5)[3]
      val corner = title.at(.001, .001)[3]
      assertTrue("a shade that is darkest in the middle: $middle $corner", corner >= 36 && middle > corner && middle < 115)
    }
  }

  @Test
  fun `the server gets the title in the size of the film`() {
    val file = FilmDrawing.titleFile("Iceland", Film.Shape.Portrait)
    assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), file.take(4).map { it.toInt() and 0xFF })
    val image = BitmapFactory.decodeByteArray(file, 0, file.size)
    assertEquals(1080 to 1920, image.width to image.height)
    assertTrue("what is behind it shows", image.at(.001, .001)[3] < 60)
  }
}
