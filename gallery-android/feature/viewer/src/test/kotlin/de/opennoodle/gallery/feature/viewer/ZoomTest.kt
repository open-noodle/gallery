package de.opennoodle.gallery.feature.viewer

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Zoom of spec 6.3 and `asset_page.widget.dart` (max 12). A portrait screen of 400 × 800 with a landscape photo of 400 × 300. */
@RunWith(AndroidJUnit4::class)
class ZoomTest {
  private val box = ZoomBox(400f, 800f, 400f, 300f)

  @Test
  fun `a double tap fills the screen at least two and a half times, around the tapped spot`() {
    val (scale, x, y) = box.doubleTap(1f, 300f, 400f)
    // 800 / 300 fills the height, more than 2.5.
    assertEquals(800f / 300f, scale, .001f)
    // The spot right of the middle moves to the left, within the edge.
    assertEquals(-(300f - 200f) * (scale - 1), x, .001f)
    assertEquals(0f, y, .001f)
    assertEquals(Triple(1f, 0f, 0f), box.doubleTap(scale, 300f, 400f))
  }

  @Test
  fun `at rest the photo keeps to its edges, and past them it follows at a third`() {
    val scale = 2f
    // 800 wide: 200 to each side.
    assertEquals(200f, box.boundX(500f, scale), .001f)
    assertEquals(-200f, box.boundX(-500f, scale), .001f)
    // 600 high in 800: no room.
    assertEquals(0f, box.boundY(90f, scale), .001f)
    // 10 to the edge as far as the finger, the other 20 a third of it.
    assertEquals(200f + 20f / 3, box.rubberX(190f, 30f, scale), .01f)
    assertEquals(100f, box.rubberX(90f, 10f, scale), .001f)
  }

  @Test
  fun `pinching beyond the largest size or below the smallest resists, and lets go to them`() {
    assertTrue("resists past 12", box.pinched(12f, 2f) < 24f)
    assertTrue("resists below 1", box.pinched(1f, .5f) > .5f)
    assertEquals(6f, box.pinched(3f, 2f), .001f)
    assertEquals(12f, box.settled(14f), 0f)
    assertEquals(1f, box.settled(.8f), 0f)
    assertEquals(5f, box.settled(5f), 0f)
  }

  @Test
  fun `a flight goes from the cell to the photo, and past the cell no further than its own size`() {
    val cell = RectF(10f, 20f, 110f, 120f)
    val full = RectF(0f, 250f, 400f, 550f)
    val out = RectF()
    flightRect(cell, full, 0f, out)
    assertEquals(cell, out)
    flightRect(cell, full, 1f, out)
    assertEquals(full, out)
    flightRect(cell, full, .5f, out)
    assertEquals(RectF(5f, 135f, 255f, 335f), out)
    for (p in listOf(-.01f, -.1f, -.3f, -1f)) {
      flightRect(cell, full, p, out)
      val reach = RectF(cell).apply { inset(-cell.width(), -cell.height()) }
      assertTrue("$p: $out within $reach", reach.contains(out))
      assertTrue("$p: not larger than the cell", out.width() <= cell.width() + .01f)
    }
  }

  @Test
  fun `a photo fits the screen whatever its shape`() {
    val out = RectF()
    fitRect(4000, 3000, 400f, 800f, out)
    assertEquals(RectF(0f, 250f, 400f, 550f), out)
    fitRect(1000, 4000, 400f, 800f, out)
    assertEquals(RectF(100f, 0f, 300f, 800f), out)
    // Unknown: a square.
    fitRect(null, null, 400f, 800f, out)
    assertEquals(RectF(0f, 200f, 400f, 600f), out)
  }

  @Test
  fun `a photo opens at its own shape while only the square cell picture is there, so it does not shrink when the larger one comes`() {
    val out = RectF()
    // The tile's picture, cut to a square, stands in during the flight: the photo's own size decides the shape.
    fitPhoto(pictureWidth = 250, pictureHeight = 250, isCut = true, width = 4000, height = 3000, boxWidth = 400f, boxHeight = 800f, out = out)
    assertEquals(RectF(0f, 250f, 400f, 550f), out)
    // The larger picture is the photo itself: its shape decides, also where the size known was wrong.
    fitPhoto(pictureWidth = 1440, pictureHeight = 1080, isCut = false, width = 3000, height = 4000, boxWidth = 400f, boxHeight = 800f, out = out)
    assertEquals(RectF(0f, 250f, 400f, 550f), out)
    // A cut picture and no size known: a square, as before.
    fitPhoto(pictureWidth = 250, pictureHeight = 250, isCut = true, width = null, height = null, boxWidth = 400f, boxHeight = 800f, out = out)
    assertEquals(RectF(0f, 200f, 400f, 600f), out)
    // No picture yet: the size known.
    fitPhoto(pictureWidth = null, pictureHeight = null, isCut = false, width = 1000, height = 4000, boxWidth = 400f, boxHeight = 800f, out = out)
    assertEquals(RectF(100f, 0f, 300f, 800f), out)
  }
}
