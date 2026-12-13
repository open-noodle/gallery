package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlacesTest {
  private fun place(city: String) = Place(
    city, 1,
    AssetDetails(
      AssetRef(RowKey(0, 1), RemoteId(0, 1)), null, AssetKind.Image, "", 0, null, null, null, null, false, false, null, false, false, null,
      null, null, null, null, null, null, 0,
    ),
    null,
  )

  @Test
  fun `a filter is of days, or of a range, whose ends are its own`() {
    val now = 100L * 24 * 60 * 60 * 1000
    assertNull(MapFilter().since(now))
    assertEquals(93L * 24 * 60 * 60 * 1000, MapFilter(days = 7).since(now))
    assertEquals(5L, MapFilter(days = 7, from = 5).since(now))
    assertNull("days mean nothing beside an end of a range", MapFilter(days = 7, to = 5).since(now))
    assertEquals(5L, MapFilter(to = 5).until)
  }
}
