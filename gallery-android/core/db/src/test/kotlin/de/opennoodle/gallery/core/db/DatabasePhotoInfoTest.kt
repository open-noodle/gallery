package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.GeoPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The details sheet without the server (slice 23): what was synced of a photo, and where else the viewer finds it. */
class DatabasePhotoInfoTest {
  private suspend fun World.info(name: String, account: AccountKey = session.account) = DatabaseCollections(db).photoInfo(account, id(name)).first()

  private suspend fun World.exif(
    asset: String, taken: String? = "2024-03-01T09:08:07Z", zone: String? = "Europe/Berlin", description: String? = "At the lake", rating: Int? = 4,
    make: String? = "Pixel", model: String? = "8a", at: GeoPoint? = GeoPoint(52.5, 13.4),
  ) = db.write {
    upsert(
      RemoteTable.RemoteExif, id(asset), "Berlin", "Berlin", "Germany", taken?.let(World::millis), description, 3000, 4000, "1/250", 1.8, 2_345_678L, 6.4,
      at?.latitude, at?.longitude, 50, make, model, "wide", null, zone, rating, null,
    )
  }

  @Test
  fun `what the camera and the server wrote, and the owner's name`() = world {
    user("Hannah")
    asset("theirs", owner = "Hannah")
    exif("theirs")
    val info = info("theirs")!!
    assertEquals(id("Hannah"), info.owner)
    assertEquals("Hannah", info.ownerName)
    val exif = info.exif!!
    assertEquals(World.millis("2024-03-01T09:08:07Z"), exif.takenAt)
    assertEquals("Europe/Berlin", exif.timeZone)
    assertEquals("At the lake", exif.description)
    assertEquals(4, exif.rating)
    assertEquals(listOf("Pixel", "8a", "wide", "1/250"), listOf(exif.make, exif.model, exif.lens, exif.exposureTime))
    assertEquals(listOf(1.8, 6.4), listOf(exif.fNumber, exif.focalLength))
    assertEquals(50, exif.iso)
    assertEquals(2_345_678L, exif.fileSize)
    assertEquals(GeoPoint(52.5, 13.4), exif.at)
    assertEquals(listOf("Berlin", "Berlin", "Germany"), listOf(exif.city, exif.state, exif.country))
  }

  @Test
  fun `before the server sent its facts there are none, and a photo that is not here is nothing`() = world {
    asset("mine")
    assertNull(info("mine")!!.exif)
    assertNull("an owner who is not synced has no name", info("mine")!!.ownerName)
    assertNull(info("never synced"))
  }

  @Test
  fun `blanks and what a server should not send are cleaned`() = world {
    asset("mine")
    exif("mine", description = "  first line\u0000 ‮ ", make = "  ", model = null, zone = "", at = GeoPoint(120.0, 13.0))
    val exif = info("mine")!!.exif!!
    assertNull(exif.make)
    assertNull(exif.timeZone)
    assertNull("not a place on earth", exif.at)
    assertEquals(false, exif.description.contains('\u0000'))
  }

  @Test
  fun `its albums and its spaces by any way in, each once, by name`() = world {
    asset("mine", library = "library")
    ownedAlbum("Zoo", viewer, "mine")
    ownedAlbum("alps", viewer, "mine")
    ownedAlbum("other", viewer)
    for (s in listOf("direct", "by album", "by library", "not mine")) space(s)
    for (s in listOf("direct", "by album", "by library")) member(s)
    inSpace("direct", "mine")
    inSpace("not mine", "mine")
    spaceAlbum("linked")
    link("by album", "linked")
    inAlbum("linked", "mine")
    linkLibrary("by library", "library")
    // Reached twice, listed once.
    inSpace("by album", "mine")
    val info = info("mine")!!
    assertEquals(listOf("alps", "Zoo"), info.albums.map { it.name })
    assertEquals(listOf("by album", "by library", "direct"), info.spaces.map { it.name })
  }

  @Test
  fun `of another account nothing`() = world {
    asset("mine")
    exif("mine")
    assertNull(info("mine", AccountKey(id("somebody"), "else")))
  }

  @Test
  fun `an edit the server confirmed shows at once`() = world {
    asset("mine")
    exif("mine")
    coroutineScope {
      val seen = Channel<String>(Channel.UNLIMITED)
      val job = launch(Dispatchers.Default) { DatabaseCollections(db).photoInfo(session.account, id("mine")).collect { seen.send(it!!.exif!!.description) } }
      assertEquals("At the lake", withTimeout(LONG) { seen.receive() })
      db.write(urgent = true) { patchDescription(id("mine"), "New words", 1L) }
      assertEquals("New words", withTimeout(LONG) { seen.receive() })
      job.cancelAndJoin()
    }
  }
}
