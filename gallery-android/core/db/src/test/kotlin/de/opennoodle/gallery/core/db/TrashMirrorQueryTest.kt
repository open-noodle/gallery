package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.model.DeviceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Device trash mirroring (`trashed_local_asset_repository_test.dart`). Given the server's photos and the phone's files, when the
 * mirror asks, then it moves only files of backed-up albums whose bytes the user's own photo has in the server's trash, and brings
 * back only what it moved itself once the user's own photo with those bytes is out of the server's trash again.
 */
class TrashMirrorQueryTest {
  private suspend fun World.toTrash() = db.read { mirrorToTrash(session) }?.map { fileName(it.row.low) }

  private suspend fun World.toRestore() = db.read { mirrorToRestore(session) }?.map { it.device }

  private suspend fun World.keyOf(name: String): DeviceKey =
    db.read { single("SELECT volume, store_version, media_id FROM device_asset WHERE name = ?1", name) { DeviceKey(it.text(0), it.text(1), it.long(2)) } }!!

  /** As the mirror records a file it moved, and as the scan then finds it gone from the phone. */
  private suspend fun World.moved(name: String) {
    val photo = db.read { mirrorToTrash(session) }!!.single { fileName(it.row.low) == name }
    db.write { mirroredToTrash(session, listOf(photo)) }
    db.write { execute("DELETE FROM device_asset WHERE name = ?1", name) }
  }

  private fun phone(block: suspend World.() -> Unit) = world {
    album("camera", AlbumSelection.Selected, camera = true)
    block()
  }

  @Test
  fun `nothing is moved or brought back before a complete sync`() = phone {
    asset("a", deleted = true)
    file("a", "camera")
    assertNull(toTrash())
    assertNull(toRestore())
  }

  @Test
  fun `trashes when the current user's own remote copy is deleted`() = phone {
    asset("mine", deleted = true)
    file("mine", "camera")
    asset("kept")
    file("kept", "camera")
    completeSync()
    assertEquals(listOf("mine"), toTrash())
  }

  @Test
  fun `does not trash when only a partner's remote copy is deleted`() = phone {
    partner("anna")
    asset("hers", owner = "anna", deleted = true)
    file("hers", "camera")
    asset("both", deleted = true)
    asset("hers too", owner = "anna", checksum = "bytes of both", deleted = true)
    file("both", "camera")
    asset("of a library", library = "lib", deleted = true)
    file("of a library", "camera")
    completeSync()
    assertEquals(listOf("both"), toTrash())
  }

  @Test
  fun `a file of an album that is not backed up stays`() = phone {
    album("Downloads", AlbumSelection.None)
    asset("download", deleted = true)
    file("download", "Downloads")
    completeSync()
    assertEquals(emptyList<String>(), toTrash())
  }

  @Test
  fun `what was moved is not moved again, and is brought back when the user's own photo is out of the trash`() = phone {
    asset("a", deleted = true)
    file("a", "camera")
    completeSync()
    val key = keyOf("a")
    moved("a")
    assertEquals(emptyList<String>(), toTrash())
    assertEquals(emptyList<DeviceKey>(), toRestore())
    asset("a")
    assertEquals(listOf(key), toRestore())
    db.write { forgetMirrored(listOf(key)) }
    assertEquals(emptyList<DeviceKey>(), toRestore())
  }

  @Test
  fun `restores when the current user's own remote copy is live`() = phone {
    asset("a", deleted = true)
    file("a", "camera")
    completeSync()
    val key = keyOf("a")
    moved("a")
    asset("a")
    assertEquals(listOf(key), toRestore())
    assertEquals("bytes the server had", World.sha1("bytes of a").toList(), db.read { mirrorToRestore(session) }!!.single().sha1.toList())
  }

  @Test
  fun `does not restore based on a partner's live remote copy`() = phone {
    partner("anna")
    asset("a", deleted = true)
    file("a", "camera")
    completeSync()
    moved("a")
    asset("hers", owner = "anna", checksum = "bytes of a")
    assertEquals(emptyList<DeviceKey>(), toRestore())
  }

  @Test
  fun `a photo moved into the locked folder is not brought back to the phone`() = phone {
    asset("a", deleted = true)
    file("a", "camera")
    completeSync()
    moved("a")
    asset("a", visibility = "locked")
    assertEquals(emptyList<DeviceKey>(), toRestore())
  }

  @Test
  fun `another user brings back nothing the first one's trash moved`() = phone {
    asset("a", deleted = true)
    file("a", "camera")
    completeSync()
    moved("a")
    db.write { execute("UPDATE device_trash_mirror SET owner_id = ?1", id("someone else").toBytes()) }
    asset("a")
    assertEquals(emptyList<DeviceKey>(), toRestore())
  }
}
