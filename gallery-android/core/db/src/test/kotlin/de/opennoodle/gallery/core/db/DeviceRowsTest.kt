package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.db.World.Companion.NOON
import de.opennoodle.gallery.core.db.World.Companion.millis
import de.opennoodle.gallery.core.db.World.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a scan leaves behind (4.5, device index). Which rows it looks at is slice 7's. */
class DeviceRowsTest {
  private suspend fun World.scan(
    size: Long = 1_000, modified: Long = millis(NOON), generation: Long = 1, album: String = "camera", volume: String = "external_primary",
    version: String = "v1", id: Long = 1, name: String = "photo.jpg", favorite: Boolean = false,
  ): Long = db.write {
    val key = single("SELECT album_key FROM device_album WHERE bucket_id = ?1", album) { it.long(0) }!!
    putDeviceAsset(
      DeviceAssetRow(
        DeviceKey(volume, version, id), key, name, ".jpg", "image", "image", size, modified, generation, modified, isFavorite = favorite,
      ),
      zone,
    )
  }

  private suspend fun World.hash(row: Long, bytes: String, size: Long = 1_000, modified: Long = millis(NOON)) =
    db.write { setChecksum(row, size, modified, sha1(bytes)) }

  /** state, checksum, previous checksum */
  private suspend fun World.version(row: Long) = db.read {
    single("SELECT state, hex(checksum), hex(previous_checksum) FROM device_asset WHERE row_key = ?1", row) { Triple(it.text(0), it.text(1), it.text(2)) }
  }

  private fun hex(text: String) = sha1(text).joinToString("") { "%02X".format(it) }

  private fun device(block: suspend World.() -> Unit) = world {
    album("camera", camera = true)
    album("other")
    block()
  }

  @Test
  fun `a new file waits to be hashed`() = device {
    assertEquals(Triple("pending", "", ""), version(scan()))
  }

  @Test
  fun `scanning it again changes nothing`() = device {
    val row = scan()
    hash(row, "a")
    assertEquals(row, scan())
    assertEquals(Triple("hashed", hex("a"), ""), version(row))
  }

  @Test
  fun `a new size or time invalidates the hash and keeps it as the previous one`() = device {
    for ((size, modified) in listOf(2_000L to millis(NOON), 1_000L to millis(NOON) + 1)) {
      val row = scan()
      hash(row, "a")
      val changed = scan(size = size, modified = modified)
      assertEquals(Triple("pending", "", hex("a")), version(changed))
      // Back to where it was: the old hash is not trusted again.
      assertEquals(Triple("pending", "", hex("a")), version(scan()))
    }
  }

  @Test
  fun `where only the generation moved the hash stays, to be checked`() = device {
    val row = scan()
    hash(row, "a")
    scan(generation = 2)
    assertEquals(Triple("recheck", hex("a"), ""), version(row))
    hash(row, "a")
    assertEquals(Triple("hashed", hex("a"), ""), version(row))
  }

  @Test
  fun `a recheck that finds other bytes, an edit within the second, is a new version`() = device {
    val row = scan()
    hash(row, "a")
    scan(generation = 2)
    hash(row, "b")
    assertEquals(Triple("hashed", hex("b"), hex("a")), version(row))
  }

  @Test
  fun `a hash of a version that is gone is dropped`() = device {
    val row = scan()
    scan(size = 2_000)
    assertFalse(hash(row, "a"))
    assertEquals(Triple("pending", "", ""), version(row))
    assertTrue(hash(row, "b", size = 2_000))
    assertFalse(hash(row + 1_000, "b"))
  }

  @Test
  fun `a file not hashed yet keeps the previous hash through further edits`() = device {
    val row = scan()
    hash(row, "a")
    scan(size = 2_000)
    scan(size = 3_000)
    assertEquals(Triple("pending", "", hex("a")), version(row))
  }

  @Test
  fun `moving and renaming keep the row and the hash`() = device {
    val row = scan()
    hash(row, "a")
    assertEquals(row, scan(album = "other", name = "renamed.jpg"))
    assertEquals(Triple("hashed", hex("a"), ""), version(row))
    assertEquals("other", db.read { single("SELECT bucket_id FROM device_asset JOIN device_album USING (album_key)") { it.text(0) } })
  }

  @Test
  fun `ids are only comparable within a volume and a store version`() = device {
    val rows = setOf(scan(), scan(volume = "card"), scan(version = "v2"), scan(id = 2))
    assertEquals(4, rows.size)
  }

  @Test
  fun `sweeping an album that has photos fails instead of taking them along`() = device {
    scan()
    assertThrows(androidx.sqlite.SQLiteException::class.java) { runBlocking { db.write { execute("DELETE FROM device_album WHERE bucket_id = 'camera'") } } }
    db.write { execute("DELETE FROM device_album WHERE bucket_id = 'other'") }
    assertEquals(1L, db.read { long("SELECT count(*) FROM device_asset") })
  }

  @Test
  fun `a choice outlives its album`() = device {
    album("other", AlbumSelection.Selected)
    db.write { execute("DELETE FROM device_album WHERE bucket_id = 'other'") }
    album("other")
    file("photo", "other")
    assertEquals(listOf("photo"), timeline())
  }

  @Test
  fun `a hash without its state, or a state without its hash, cannot be stored`() = device {
    val row = scan()
    for (change in listOf("state = 'hashed'", "checksum = x'01'")) {
      assertThrows(androidx.sqlite.SQLiteException::class.java) { runBlocking { db.write { execute("UPDATE device_asset SET $change WHERE row_key = $row") } } }
    }
  }

  @Test
  fun `the queue of files to hash is an index, the newest first`() = device {
    scan(id = 1, modified = millis(NOON))
    scan(id = 2, modified = millis(NOON) + 1)
    hash(scan(id = 3), "c")
    val sql = "SELECT media_id FROM device_asset WHERE state = 'pending' ORDER BY created_at DESC"
    assertEquals(listOf(2L, 1L), db.read { query(sql) { it.long(0) } })
    assertEquals(
      listOf("SEARCH device_asset USING INDEX device_asset_state (state=?)"), db.read { query("EXPLAIN QUERY PLAN $sql") { it.text(3) } },
    )
  }

  @Test
  fun `a favorite is only another tile, an edit is more`() = device {
    val row = scan()
    hash(row, "a")
    var version = db.version.value
    scan(favorite = true)
    assertEquals(setOf(row), db.changesSince(version).retiled)
    version = db.version.value
    scan(favorite = true, album = "other")
    assertEquals(null, db.changesSince(version).retiled)
    assertNotEquals(version, db.version.value)
  }
}
