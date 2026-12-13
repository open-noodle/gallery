package de.opennoodle.gallery.feature.widget

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class PicturePlanTest {
  private fun box(vararg sizes: Pair<Int, Int>, maxBytes: Long = Long.MAX_VALUE) = WidgetBox(sizes.map { PixelSize(it.first, it.second) }, maxBytes)
  private fun plan(width: Int, height: Int, box: WidgetBox) = PicturePlan.of(PixelSize(width, height), box)

  @Test
  fun `a picture becomes as large as the widget and loses what would not be seen`() {
    assertEquals(PicturePlan(PixelSize(750, 750), PixelSize(300, 300)), plan(1000, 750, box(300 to 300)))
    assertEquals("not larger than it is", PicturePlan(PixelSize(100, 100), PixelSize(100, 100)), plan(200, 100, box(300 to 300)))
  }

  @Test
  fun `what either way of holding the phone shows is kept`() {
    // Upright it shows a tall part of it, sideways a wide one.
    assertEquals(PicturePlan(PixelSize(1000, 1000), PixelSize(400, 400)), plan(1000, 1000, box(200 to 400, 400 to 200)))
    val plan = plan(2000, 1000, box(300 to 300, 600 to 200))
    assertEquals(PixelSize(2000, 1000), plan.keep)
  }

  @Test
  fun `its bytes stay below what Android takes, whatever the sizes`() {
    val random = Random(35)
    repeat(2_000) {
      val screen = PixelSize(random.nextInt(320, 3_000), random.nextInt(320, 3_000))
      val box = WidgetBox(List(2) { PixelSize(random.nextInt(1, 4_000), random.nextInt(1, 4_000)) }, WidgetBox.maxBytes(screen))
      val picture = PixelSize(random.nextInt(1, 9_000), random.nextInt(1, 9_000))
      val plan = PicturePlan.of(picture, box)
      val text = "$picture in $box: $plan"
      assertTrue(text, 4L * plan.size.width * plan.size.height <= max(4, box.maxBytes))
      assertTrue(text, 2 * 4L * plan.size.width * plan.size.height <= 6L * screen.width * screen.height)
      assertTrue(text, plan.keep.width in 1..picture.width && plan.keep.height in 1..picture.height)
      assertTrue(text, plan.size.width in 1..plan.keep.width && plan.size.height in 1..plan.keep.height)
      // Not distorted by more than a pixel.
      val scale = max(plan.size.width / plan.keep.width.toDouble(), plan.size.height / plan.keep.height.toDouble())
      assertTrue(text, abs(plan.size.width - plan.keep.width * scale) <= 1 && abs(plan.size.height - plan.keep.height * scale) <= 1)
    }
  }

  @Test
  fun `what is kept is the middle, as large as planned`() {
    val picture = bitmap(300, 100, 0xFFFF0000.toInt())
    for (x in 100 until 200) for (y in 0 until 100) picture.setPixel(x, y, 0xFF0000FF.toInt())
    val bytes = picture.forWidget(box(50 to 50))
    val out = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    assertEquals(50 to 50, out.width to out.height)
    for ((x, y) in listOf(5 to 5, 45 to 45, 25 to 25)) {
      val pixel = out.getPixel(x, y)
      assertTrue("$x $y: ${pixel.toUInt().toString(16)}", pixel and 0xff > 200 && (pixel shr 16) and 0xff < 60)
    }
  }

  @Test
  fun `a picture is asked for as large as the longest side of the widget, and no larger than the server's previews`() {
    assertEquals(400, box(200 to 400, 300 to 100).side)
    assertEquals(1440, box(2_000 to 400).side)
  }
}
