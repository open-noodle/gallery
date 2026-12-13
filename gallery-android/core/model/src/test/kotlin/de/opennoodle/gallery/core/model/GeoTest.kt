package de.opennoodle.gallery.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

/** mobile/test/gallery/utils/geo_uri_test.dart, and the edges of the world. */
class GeoTest {
  @Test
  fun `a place for map apps has no host, and a comma that is one`() {
    assertEquals("geo:31.2304,121.4737?q=31.2304,121.4737&z=16", GeoLink.geo(GeoPoint(31.2304, 121.4737)))
    assertEquals("geo:-33.8568,-151.2153?q=-33.8568,-151.2153&z=16", GeoLink.geo(GeoPoint(-33.8568, -151.2153)))
    val read = URI(GeoLink.geo(GeoPoint(48.8584, 2.2945)))
    assertEquals("geo", read.scheme)
    assertEquals(null, read.host)
    assertEquals("48.8584,2.2945?q=48.8584,2.2945&z=16", read.schemeSpecificPart)
  }

  @Test
  fun `coordinates are never written with an exponent`() {
    assertEquals("geo:0.0001,-0.00000001?q=0.0001,-0.00000001&z=3", GeoLink.geo(GeoPoint(0.0001, -0.00000001), zoom = 3))
    assertEquals("geo:0.0,100.0?q=0.0,100.0&z=16", GeoLink.geo(GeoPoint(0.0, 100.0)))
  }

  @Test
  fun `where no app takes it there is the web`() {
    assertEquals("https://openstreetmap.org?mlat=48.8584&mlon=2.2945#map=16/48.8584/2.2945", GeoLink.openStreetMap(GeoPoint(48.8584, 2.2945)))
  }

  @Test
  fun `bounds hold their edges, on either side of the date line`() {
    val europe = GeoBounds(35.0, -10.0, 60.0, 30.0)
    assertTrue(GeoPoint(35.0, -10.0) in europe)
    assertTrue(GeoPoint(60.0, 30.0) in europe)
    assertFalse(GeoPoint(34.9, 0.0) in europe)
    assertFalse(GeoPoint(50.0, 30.1) in europe)
    val fiji = GeoBounds(-20.0, 170.0, -10.0, -170.0)
    assertTrue(fiji.crossesDateLine)
    assertTrue(GeoPoint(-15.0, 179.0) in fiji)
    assertTrue(GeoPoint(-15.0, -179.0) in fiji)
    assertFalse(GeoPoint(-15.0, 0.0) in fiji)
  }

  @Test
  fun `a map that shows the world more than once shows all of it`() {
    assertEquals(GeoBounds(-85.0, -180.0, 85.0, 180.0), GeoBounds.shown(-85.0, -250.0, 85.0, 250.0))
    assertEquals(GeoBounds(-85.0, -180.0, 85.0, 180.0), GeoBounds.shown(-85.0, -180.0, 85.0, 180.0))
    assertEquals("past the date line", GeoBounds(0.0, 170.0, 10.0, -170.0), GeoBounds.shown(0.0, 170.0, 10.0, 190.0))
    assertEquals("the other way", GeoBounds(0.0, 170.0, 10.0, -170.0), GeoBounds.shown(0.0, -190.0, 10.0, -170.0))
    assertEquals(GeoBounds(-90.0, 1.0, 90.0, 2.0), GeoBounds.shown(-95.0, 1.0, 95.0, 2.0))
  }

  @Test
  fun `a longitude goes around`() {
    assertEquals(GeoPoint(0.0, -170.0), GeoPoint.of(0.0, 190.0))
    assertEquals(GeoPoint(0.0, 170.0), GeoPoint.of(0.0, -550.0))
    assertEquals(GeoPoint(90.0, 180.0), GeoPoint.of(91.0, 180.0))
    assertFalse(GeoPoint(90.1, 0.0).isValid)
    assertTrue(GeoPoint(-90.0, 180.0).isValid)
  }
}
