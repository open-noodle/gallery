package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.db.World.Companion.NOON
import de.opennoodle.gallery.core.db.World.Companion.millis
import de.opennoodle.gallery.core.db.World.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** RowKey: what a selection, a scroll anchor or an open viewer holds on to (4.2, AssetRef). */
class IdentityTest {
  private suspend fun World.keyOf(name: String) = timeline().indexOf(name).let { snapshot().keyLow(it) }

  private suspend fun World.distinct() = snapshot().let { s -> assertEquals(s.size, List(s.size) { s.keyLow(it) }.toSet().size) }

  @Test
  fun `an uploaded photo keeps the key and the place it had on the device`() = world {
    album("camera", camera = true)
    file("newer", "camera", at = "2024-01-01T12:00:02Z")
    file("photo", "camera", at = "2024-01-01T12:00:01Z")
    file("older", "camera", at = "2024-01-01T12:00:00Z")
    val before = snapshot()
    asset("photo on the server", checksum = "bytes of photo", at = "2024-01-01T12:00:01Z")
    assertEquals(listOf("newer", "photo on the server", "older"), timeline())
    assertEquals(List(3) { before.key(it) }, snapshot().let { s -> List(3) { s.key(it) } })
  }

  @Test
  fun `and keeps it when it is synced again, favorited or trashed and back`() = world {
    album("camera", camera = true)
    file("photo", "camera")
    val key = keyOf("photo")
    asset("remote", checksum = "bytes of photo")
    asset("remote", checksum = "bytes of photo", favorite = true)
    asset("remote", checksum = "bytes of photo", deleted = true)
    asset("remote", checksum = "bytes of photo")
    assertEquals(key, keyOf("remote"))
  }

  @Test
  fun `a photo deleted on the server is its device file again`() = world {
    album("camera", camera = true)
    file("photo", "camera")
    val key = keyOf("photo")
    asset("remote", checksum = "bytes of photo")
    deleteAsset("remote")
    assertEquals(key, keyOf("photo"))
  }

  @Test
  fun `a file that turns out to be a photo the server already shows joins that row`() = world {
    asset("remote", checksum = "same")
    val key = keyOf("remote")
    album("camera", camera = true)
    val row = file("device", "camera", checksum = null)
    db.write { setChecksum(row, 1_000, millis(NOON), sha1("same")) }
    assertEquals(key, keyOf("remote"))
    assertNotEquals(key, row)
  }

  @Test
  fun `a partner's identical photo is another photo`() = world {
    partner("partner")
    album("camera", camera = true)
    file("photo", "camera")
    val key = keyOf("photo")
    asset("partner's", owner = "partner", checksum = "bytes of photo")
    assertNotEquals(key, keyOf("partner's"))
    asset("mine", checksum = "bytes of photo")
    assertEquals(key, keyOf("mine"))
    distinct()
  }

  @Test
  fun `only one of two server copies continues a device file`() = world {
    album("camera", camera = true)
    file("photo", "camera")
    asset("uploaded", checksum = "bytes of photo")
    asset("in a library", checksum = "bytes of photo", library = "library")
    assertEquals(2, timeline().size)
    distinct()
  }

  @Test
  fun `an edited file is a new photo beside the one it was`() = world {
    album("camera", camera = true)
    file("photo", "camera")
    val key = keyOf("photo")
    asset("remote", checksum = "bytes of photo")
    // When the file is written over, its version changes and it is hashed again.
    val edited = db.write {
      val album = single("SELECT album_key FROM device_album") { it.long(0) }!!
      putDeviceAsset(
        DeviceAssetRow(
          DeviceKey("external_primary", "v1", 100), album, "photo.jpg", ".jpg", "image", "image", 2_000, millis(NOON), 2, millis(NOON),
        ),
        zone,
      )
    }
    assertEquals(2, snapshot().size)
    distinct()
    assertEquals(key, db.read { long("SELECT row_key FROM remote_asset") })
    assertNotEquals(key, edited)
    db.write { setChecksum(edited!!, 2_000, millis(NOON), sha1("edited")) }
    assertEquals(2, snapshot().size)
    distinct()
  }

  @Test
  fun `a file found to hold other bytes is a new photo too`() = world {
    album("camera", camera = true)
    val row = file("photo", "camera")
    asset("remote", checksum = "bytes of photo")
    db.write { setChecksum(row, 1_000, millis(NOON), sha1("edited within the second")) }
    assertEquals(2, snapshot().size)
    distinct()
    assertEquals(row, db.read { long("SELECT row_key FROM remote_asset") })
  }

  @Test
  fun `an edit before the upload is the same photo`() = world {
    album("camera", camera = true)
    val row = file("photo", "camera")
    db.write { setChecksum(row, 1_000, millis(NOON), sha1("edited")) }
    assertEquals(listOf(row), snapshot().let { s -> List(s.size) { s.keyLow(it) } })
  }

  @Test
  fun `the same bytes under a new id, as after a server restore, keep the key`() = world {
    asset("before", checksum = "same")
    val key = keyOf("before")
    asset("after", checksum = "same")
    assertEquals(listOf("after"), timeline())
    assertEquals(key, keyOf("after"))
  }

  @Test
  fun `keys are never handed out twice`() = world {
    asset("a")
    val key = keyOf("a")
    deleteAsset("a")
    asset("b")
    assertNotEquals(key, keyOf("b"))
  }
}
