package de.opennoodle.gallery.ui.map

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class MarkerPicturesTest {
  private val colors = MarkerPictures.Colors(Color.WHITE, Color.BLUE, Color.WHITE)
  private val pictures = MarkerPictures(2f, Locale.ENGLISH, colors)
  private val middle = pictures.side / 2

  @Test
  fun `the photo, framed, or its color where it has not come`() {
    val photo = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
    assertEquals(Color.RED, pictures.draw(photo, Color.GREEN, 1).getPixel(middle, middle))
    val plain = pictures.draw(null, Color.GREEN, 1)
    assertEquals(Color.GREEN, plain.getPixel(middle, middle))
    assertEquals(Color.WHITE, plain.getPixel(middle, middle - 51))
    assertEquals(0, plain.getPixel(0, 0))
    assertNotEquals("nobody sees what has no color", 0, pictures.draw(null, 0, 1).getPixel(middle, middle))
  }

  @Test
  fun `how many there are, on those that are more than one`() {
    val corner = 127
    assertNotEquals(Color.BLUE, pictures.draw(null, Color.GREEN, 1).getPixel(corner, 22))
    assertEquals(Color.BLUE, pictures.draw(null, Color.GREEN, 2).getPixel(corner, 22))
    assertEquals("999", pictures.countText(999))
    assertEquals("12K", pictures.countText(12_345))
    assertEquals("١٢", MarkerPictures(1f, Locale.forLanguageTag("ar-EG"), colors).countText(12))
  }
}
