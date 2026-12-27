package de.opennoodle.gallery.core.rest.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same as `StageZoomTests` of the iOS app. */
class StageZoomTest {
  private val sides = StageZoom.Sides(300.0, 200.0, 320.0, 400.0)

  @Test
  fun `what lies under the fingers stays there`() {
    val zoom = StageZoom().pinched(2.0, 100.0, 0.0, sides)
    assertEquals(StageZoom(2.0, -100.0, 0.0), zoom)
    assertEquals(StageZoom(3.0, -200.0, 0.0), zoom.pinched(1.5, 100.0, 0.0, sides))
  }

  @Test
  fun `it is never smaller than it fits nor larger than four times`() {
    assertEquals(StageZoom(), StageZoom().pinched(.5, 50.0, 50.0, sides))
    assertFalse(StageZoom().isZoomed)
    val most = StageZoom().pinched(9.0, 0.0, 0.0, sides)
    assertEquals(4.0, most.scale, 0.0)
    assertTrue(most.isZoomed)
    assertEquals(StageZoom(), most.moved(500.0, 0.0, sides).pinched(.1, 90.0, 10.0, sides))
  }

  @Test
  fun `the photo keeps to the edges it reaches`() {
    assertEquals("all of it is there already", StageZoom(), StageZoom().moved(50.0, 50.0, sides))
    val zoom = StageZoom().pinched(2.0, 0.0, 0.0, sides).moved(900.0, 900.0, sides)
    assertEquals("as high as the stage, so it stays in the middle", StageZoom(2.0, 140.0, 0.0), zoom)
    assertEquals(-140.0, zoom.moved(-900.0, 0.0, sides).x, 0.0)
  }
}
