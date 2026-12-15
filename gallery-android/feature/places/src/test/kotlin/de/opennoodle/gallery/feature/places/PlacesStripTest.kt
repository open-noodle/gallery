package de.opennoodle.gallery.feature.places

import org.junit.Assert.assertEquals
import org.junit.Test

/** iOS `PlacesModelTests.theLargerSizesShareTheirHeightBetweenTheMapAndThePlaces`, with the same numbers. */
class PlacesStripTest {
  /**
   * Given Places at large or extra large, then the map is a strip about a third of the height, 84 to 180, and under it as many whole
   * rows of places as fit, the map taking the rest: what a row would not fill, the rows fewer places leave, and the whole without any.
   */
  @Test
  fun `the larger sizes share their height between the map and the places`() {
    assertEquals(PlacesStrip.Fit(211.0 - 8 - 92, 2), PlacesStrip.fit(211.0, 46.0, 20))
    val xlarge = PlacesStrip.fit(607.0, 46.0, 20)
    assertEquals(PlacesStrip.Fit(607.0 - 8 - 9 * 46, 9), xlarge)
    assertEquals("a few places: the map the rest", PlacesStrip.Fit(607.0 - 8 - 138, 3), PlacesStrip.fit(607.0, 46.0, 3))
    assertEquals("no place: the map alone", PlacesStrip.Fit(211.0, 0), PlacesStrip.fit(211.0, 46.0, 0))
    // At the largest text, rows as tall as the room: the map keeps its least.
    assertEquals(0, PlacesStrip.fit(211.0, 130.0, 5).rows)
  }
}
