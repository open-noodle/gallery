package de.opennoodle.gallery.ui.design.components

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.toPixelMap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.theme.Brand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Given the mark, when it swirls from whole (1) to gone (0), then each petal and the whole of it move as iOS's `SwirlingMark`
 * does, and the dates and the tab's name share the way as iOS's `LogoOrDates` has them.
 */
@RunWith(AndroidJUnit4::class)
class GalleryMarkTest {
  private fun near(expected: Float, actual: Float, what: String) = assertTrue("$what: $expected, was $actual", abs(expected - actual) < .002f)

  @Test
  fun `whole, every petal stands as drawn`() {
    for (i in 0 until 5) {
      val pose = Swirl.petal(i, 1f)
      near(1f, pose.scale, "scale $i")
      near(0f, pose.degrees, "turn $i")
      near(1f, pose.alpha, "alpha $i")
    }
    near(0f, Swirl.turn(1f), "whole turn")
  }

  @Test
  fun `gone, every petal is a speck turned away and the mark a third round`() {
    for (i in 0 until 5) {
      val pose = Swirl.petal(i, 0f)
      near(.05f, pose.scale, "scale $i")
      near(140f + 25 * i, pose.degrees, "turn $i")
      near(0f, pose.alpha, "alpha $i")
    }
    near(120f, Swirl.turn(0f), "whole turn")
  }

  @Test
  fun `halfway, later petals lag behind`() {
    val first = Swirl.petal(0, .5f)
    near(.525f, first.scale, "first scale")
    near(70f, first.degrees, "first turn")
    near(1f, first.alpha, "first alpha")
    // q = (.5 - .16 × .5) / (1 - .16 × .5), eased by smoothstep.
    val third = Swirl.petal(2, .5f)
    near(.46320f, third.scale, "third scale")
    near(107.36f, third.degrees, "third turn")
    near(.95688f, third.alpha, "third alpha")
    near(60f, Swirl.turn(.5f), "whole turn")
  }

  @Test
  fun `with less motion the petals only fade`() {
    val pose = Swirl.petal(1, .5f, turns = false)
    near(1f, pose.scale, "scale")
    near(0f, pose.degrees, "turn")
    assertTrue(pose.alpha in .01f..1f)
    near(0f, Swirl.turn(.3f, turns = false), "whole turn")
  }

  @Test
  fun `the mark plays over the upper part and the dates over the lower, overlapping a little`() {
    near(1f, Swirl.mark(1f), "mark at 1")
    near(.5f, Swirl.mark(.7f), "mark at .7")
    near(0f, Swirl.mark(.4f), "mark at .4")
    near(0f, Swirl.dates(.66f), "dates at .66")
    near(.75f, Swirl.dates(.33f), "dates at .33")
    near(1f, Swirl.dates(0f), "dates at 0")
    // Both are on screen between .4 and .66: the dates come in as the last petals go.
    assertTrue(Swirl.mark(.5f) > 0f && Swirl.dates(.5f) > 0f)
    near(1f, Swirl.name(1f), "name at 1")
    near(0f, Swirl.name(.58f), "name at .58")
  }

  private fun draw(shown: Float): List<Int> {
    val bitmap = ImageBitmap(96, 96)
    CanvasDrawScope().draw(Density(3f), LayoutDirection.Ltr, Canvas(bitmap), Size(96f, 96f)) { drawGalleryMark(shown) }
    val pixels = bitmap.toPixelMap()
    return (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y].toArgb() } }
  }

  @Test
  fun `whole, it is drawn in the logo's colours, and gone, nothing is`() {
    val whole = draw(1f).toSet()
    for (petal in Brand.petals) assertTrue("${Integer.toHexString(petal.toArgb())} in the mark", petal.toArgb() in whole)
    assertEquals(0, draw(0f).count { it ushr 24 != 0 })
    // Most of the way gone, little of it is left, and in the middle.
    val late = draw(.15f).count { it ushr 24 != 0 }
    assertTrue("$late", late in 1 until draw(1f).count { it ushr 24 != 0 } / 4)
  }
}
