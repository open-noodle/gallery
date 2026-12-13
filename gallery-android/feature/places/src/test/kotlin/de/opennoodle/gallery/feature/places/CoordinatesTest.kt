package de.opennoodle.gallery.feature.places

import de.opennoodle.gallery.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The rules of location_picker_test.dart. */
class CoordinatesTest {
  @Test
  fun `a place that is not edited keeps its full value`() {
    val point = GeoPoint(37.760078, -122.509567)
    val draft = LocationDraft.of(point)
    assertEquals("37.7601" to "-122.5096", draft.latitude to draft.longitude)
    assertEquals(point, draft.point)
    assertEquals("the half that is", GeoPoint(1.5, -122.509567), draft.copy(latitude = "1.5").point)
  }

  @Test
  fun `a comma, spaces, the digits of any language and a real minus are read`() {
    assertEquals(GeoPoint(52.52, -13.4), LocationDraft(" 52,52 ", "−13.4").point)
    assertEquals(GeoPoint(52.5, 13.0), LocationDraft("٥٢٫٥", "١٣").point)
    assertEquals(GeoPoint(-0.5, .5), LocationDraft("-.5", "+0.5").point)
  }

  @Test
  fun `what is no place is none, the ends of the world are`() {
    assertEquals(GeoPoint(90.0, -180.0), LocationDraft("90", "-180").point)
    for (text in listOf("", "-", ".", "90.1", "-91", "1e1", "NaN", "Infinity", "0x1p3", "1 2", "1d", "52.5, 13.4")) assertNull(text, LocationDraft(text, "0").point)
    assertNull(LocationDraft("0", "180.1").point)
    assertNull("nothing typed is nowhere", LocationDraft().point)
    assertNull(LocationDraft.of(null).point)
  }

  @Test
  fun `four digits are shown`() {
    assertEquals("\u20660.0000, -0.1000\u2069", LocationDraft.shown(GeoPoint(0.0, -.1)))
    assertEquals("0.0000", LocationDraft.shown(1e-9))
  }
}
