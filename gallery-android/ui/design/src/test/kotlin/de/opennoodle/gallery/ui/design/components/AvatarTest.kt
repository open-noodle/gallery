package de.opennoodle.gallery.ui.design.components

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** The server sends the picture. */
@RunWith(AndroidJUnit4::class)
class AvatarTest {
  private fun png(width: Int, height: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
    return ByteArrayOutputStream().also { bitmap.copy(Bitmap.Config.RGB_565, false).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
  }

  @Test
  fun `a picture is no larger than needed, whatever shape it has`() {
    assertEquals(250 to 250, decodeAvatar(png(250, 250))!!.let { it.width to it.height })
    assertEquals(300 to 300, decodeAvatar(png(1_200, 1_200))!!.let { it.width to it.height })
    for ((width, height) in listOf(300 to 30_000, 30_000 to 300, 4 to 60_000)) {
      val picture = decodeAvatar(png(width, height))
      assertTrue("$width x $height: ${picture?.width} x ${picture?.height}", picture == null || picture.width * picture.height <= 1_048_576)
    }
  }

  @Test
  fun `what is no picture is none`() {
    for (bytes in listOf(ByteArray(0), ByteArray(100) { 3 }, png(20, 20).copyOf(40))) assertNull(decodeAvatar(bytes))
  }
}
