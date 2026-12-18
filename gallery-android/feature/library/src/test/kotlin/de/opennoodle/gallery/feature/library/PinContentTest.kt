package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.grid.WidgetSize
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a pin with a widget of its own draws at its five sizes, and where a mosaic's photos come from (iOS `PinWidgetTests`). */
class PinContentTest {
  /** Given a tile, strip or small pin, then its cover, whatever its photos. A tile has no room for a count. */
  @Test
  fun `a tile, strip or small pin is its cover`() {
    for (size in listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Small)) {
      for (photos in listOf(null, 0, 3, 40)) assertEquals("$size $photos", PinContent.Cover, PinContent.of(size, photos, isOffline = false))
      assertEquals("$size reads no photos", 0, PinContent.most(size))
    }
    assertFalse(PinContent.showsCount(WidgetSize.Tile))
    for (size in listOf(WidgetSize.Strip, WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large)) assertTrue("$size", PinContent.showsCount(size))
  }

  /** Given a medium pin, then a mosaic of at most five of its photos (one large and four small); a large one, of nine (3×3). */
  @Test
  fun `medium and large are a mosaic of the first photos`() {
    assertEquals(5, PinContent.most(WidgetSize.Medium))
    assertEquals(9, PinContent.most(WidgetSize.Large))
    assertEquals(PinContent.Mosaic(5), PinContent.of(WidgetSize.Medium, 40, isOffline = false))
    assertEquals(PinContent.Mosaic(9), PinContent.of(WidgetSize.Large, 40, isOffline = false))
    assertEquals(PinContent.Mosaic(5), PinContent.of(WidgetSize.Medium, 5, isOffline = false))
  }

  /** Given fewer photos than the mosaic holds, then as many places as photos, which the card shares. */
  @Test
  fun `fewer photos than the mosaic holds are each shown`() {
    for (n in 1..4) assertEquals(PinContent.Mosaic(n), PinContent.of(WidgetSize.Medium, n, isOffline = false))
    for (n in 1..8) assertEquals(PinContent.Mosaic(n), PinContent.of(WidgetSize.Large, n, isOffline = false))
    assertEquals(0, PinContent.mediumBeside(1))
    assertEquals(2, PinContent.mediumBeside(3))
    assertEquals(4, PinContent.mediumBeside(5))
  }

  /** Given an empty page, photos not read yet, or no server, then the cover alone: the card keeps its size. */
  @Test
  fun `empty, loading or offline is the cover`() {
    for (size in listOf(WidgetSize.Medium, WidgetSize.Large)) {
      assertEquals("empty", PinContent.Cover, PinContent.of(size, 0, isOffline = false))
      assertEquals("still read", PinContent.Cover, PinContent.of(size, null, isOffline = false))
      assertEquals("offline", PinContent.Cover, PinContent.of(size, 12, isOffline = true))
    }
  }

  /** Given each kind of pin, then its photos are those of the page it opens; a space's person has none read here. */
  @Test
  fun `a pin's photos are its page's`() {
    val a = id("a")
    val s = id("s")
    assertEquals(TimelineScope.Favorites, Pins.scopeOf(Route.Photos(PhotoList.Favorites)))
    assertEquals(TimelineScope.Album(a), Pins.scopeOf(Route.Album(a)))
    assertEquals(TimelineScope.Space(s), Pins.scopeOf(Route.Space(s)))
    assertEquals(TimelineScope.Person(a), Pins.scopeOf(Route.Person(a)))
    assertNull(Pins.scopeOf(Route.Person(a, space = s)))
    assertEquals(TimelineScope.Partner(a), Pins.scopeOf(Route.Partner(a)))
    assertEquals(TimelineScope.DeviceAlbum("v", "b"), Pins.scopeOf(Route.DeviceAlbum("v", "b")))
  }

  /** Given a page of 12 photos, when its mosaic reads, then its first nine rows and their details, and how many there are. */
  @Test
  fun `a mosaic reads the page's first photos and its count`() = runBlocking {
    val timelines = FakeTimelines()
    timelines.lists[TimelineScope.Favorites] = TimelineState.Ready(snapshot(12))
    val read = timelines.pinPhotosOf(TimelineScope.Favorites, 9).first()
    assertEquals(12, read.count)
    assertEquals((0 until 9).map { snapshot(12).key(it) }, read.rows)
    assertEquals(read.rows, read.photos.map { it.ref.row })
    // A short page: all of it.
    timelines.lists[TimelineScope.Videos] = TimelineState.Ready(snapshot(2))
    assertEquals(2, timelines.pinPhotosOf(TimelineScope.Videos, 9).first().photos.size)
  }
}
