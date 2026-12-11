package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import org.junit.Assert.assertEquals
import org.junit.Test

class PinsTest {
  private val favorites = Route.Photos(PhotoList.Favorites)
  private val videos = Route.Photos(PhotoList.Videos)
  private val trash = Route.Photos(PhotoList.Trash)
  private val camera = Route.DeviceAlbum("external_primary", "-1739773001")
  private val partner = Route.Partner(RemoteId(1, 2))

  @Test
  fun `never changed, Favorites is pinned`() {
    assertEquals(listOf(favorites), Pins.read(null))
    assertEquals("emptied is not never changed", emptyList<Route>(), Pins.read(emptyList()))
  }

  @Test
  fun `what is written is read back, in its order`() {
    val pins = listOf(camera, trash, partner, favorites)
    assertEquals(pins, Pins.read(Pins.write(pins)))
  }

  @Test
  fun `a pin this version cannot read is left out, the others stay`() {
    val saved = listOf("""{"type":"de.opennoodle.gallery.core.model.Route.Hologram","id":"x"}""", "not json") + Pins.write(listOf(videos))
    assertEquals(listOf(videos), Pins.read(saved))
  }

  @Test
  fun `only collections of photos are pinned, each once`() {
    assertEquals(listOf(favorites), Pins.add(listOf(favorites), favorites))
    assertEquals(listOf(favorites), Pins.add(listOf(favorites), Route.Settings))
    assertEquals(listOf(favorites, partner), Pins.add(listOf(favorites), partner))
    assertEquals(listOf(favorites), Pins.read(Pins.write(listOf(favorites, Route.Settings, favorites))))
  }

  @Test
  fun `a full row takes no more`() {
    val full = (1..Pins.MOST).map { Route.Partner(RemoteId(0, it.toLong())) }
    assertEquals(full, Pins.add(full, favorites))
    assertEquals(full, Pins.read(Pins.write(full + favorites)))
  }

  @Test
  fun `a pin moves as far as the row goes, and leaves`() {
    val pins = listOf(favorites, videos, trash)
    assertEquals(listOf(videos, favorites, trash), Pins.move(pins, favorites, 1))
    assertEquals(listOf(trash, favorites, videos), Pins.move(pins, trash, -2))
    assertEquals(pins, Pins.move(pins, trash, 1))
    assertEquals(pins, Pins.move(pins, favorites, -1))
    assertEquals(pins, Pins.move(pins, camera, 1))
    assertEquals(listOf(favorites, trash), Pins.remove(pins, videos))
  }

  @Test
  fun `what may be pinned comes in sections by kind, in their order, empty ones left out`() {
    val album = Route.Album(RemoteId(3, 3))
    val space = Route.Space(RemoteId(4, 4))
    val person = Route.Person(RemoteId(5, 5))
    val candidates = listOf(camera to "Camera", partner to "Zoë's photos", person to "Ann", space to "Family", album to "Alps", videos to "Videos")
    assertEquals(
      listOf(
        PinGroup.Pages to listOf(videos to "Videos"), PinGroup.Albums to listOf(album to "Alps"), PinGroup.Spaces to listOf(space to "Family"),
        PinGroup.People to listOf(person to "Ann"), PinGroup.Partners to listOf(partner to "Zoë's photos"), PinGroup.Device to listOf(camera to "Camera"),
      ),
      PinGroup.sections(candidates, "  "),
    )
    assertEquals(listOf(PinGroup.Partners to listOf(partner to "Zoë's photos")), PinGroup.sections(candidates, "ZOE"))
    assertEquals(listOf(PinGroup.Device to listOf(camera to "Camera")), PinGroup.sections(candidates, "cam "))
    assertEquals(emptyList<Pair<PinGroup, List<Pair<Route, String>>>>(), PinGroup.sections(candidates, "zz"))
  }
}
