package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Photos deleted on the server, still on this phone (owner, 2026-12-06). Given what the server had and the phone has, when the backup
 * screen asks, then only files whose exact bytes the user's own asset had, and which the server keeps in no untrashed form, are offered.
 */
class DeletedOnServerTest {
  private suspend fun World.offered() = db.read { deletedOnServer(session) }!!.associate { fileName(it.row.low) to it.isInTrash }

  private suspend fun World.deletedForGood(vararg names: String) = db.write { deleteAssets(names.map(::id), gone = true) }

  private fun phone(block: suspend World.() -> Unit) = world {
    album("camera", AlbumSelection.Selected, camera = true)
    block()
  }

  @Test
  fun `nothing is said before a complete sync`() = phone {
    asset("a", deleted = true)
    file("a", "camera", checksum = "bytes of a")
    assertNull(db.read { deletedOnServer(session) })
  }

  @Test
  fun `one in the server's trash and one deleted there for good are both offered, and say which`() = phone {
    asset("trashed", deleted = true)
    asset("gone")
    file("trashed", "camera", checksum = "bytes of trashed")
    file("gone", "camera", checksum = "bytes of gone")
    file("kept", "camera", checksum = "bytes of nothing")
    completeSync()
    deletedForGood("gone")
    assertEquals(mapOf("trashed" to true, "gone" to false), offered())
  }

  @Test
  fun `this app's own delete for good counts as a sync's`() = phone {
    asset("a", deleted = true)
    file("a", "camera", checksum = "bytes of a")
    completeSync()
    db.write { patchDeleted(listOf(id("a")), 0) }
    assertEquals(mapOf("a" to false), offered())
  }

  @Test
  fun `a partner's deletion is not offered, nor a library's`() = phone {
    partner("anna")
    asset("hers", owner = "anna", deleted = true)
    asset("hers gone", owner = "anna")
    asset("of a library", library = "lib", deleted = true)
    for (name in listOf("hers", "hers gone", "of a library")) file(name, "camera", checksum = "bytes of $name")
    completeSync()
    deletedForGood("hers gone")
    db.write { deleteAssets(listOf(id("of a library")), gone = true) }
    assertEquals(emptyMap<String, Boolean>(), offered())
  }

  @Test
  fun `the server still has the bytes in another photo of the user, archived or locked or stale, is not offered`() = phone {
    asset("trashed", deleted = true)
    asset("also", checksum = "bytes of trashed", visibility = "archive", library = null)
    asset("gone")
    file("trashed", "camera", checksum = "bytes of trashed")
    file("gone", "camera", checksum = "bytes of gone")
    completeSync()
    deletedForGood("gone")
    // Uploaded again before the offer was answered, and locked.
    asset("again", checksum = "bytes of gone", visibility = "locked")
    assertEquals(emptyMap<String, Boolean>(), offered())
  }

  @Test
  fun `a locked photo is never shown, in the trash or deleted for good (spec 7)`() = phone {
    asset("locked in the trash", visibility = "locked", deleted = true)
    asset("locked gone", visibility = "locked")
    for (name in listOf("locked in the trash", "locked gone")) file(name, "camera", checksum = "bytes of $name")
    completeSync()
    deletedForGood("locked gone")
    assertEquals(emptyMap<String, Boolean>(), offered())
  }

  @Test
  fun `bytes no file of this phone had then are not remembered`() = phone {
    asset("a")
    completeSync()
    deletedForGood("a")
    file("a", "camera", checksum = "bytes of a")
    assertEquals(emptyMap<String, Boolean>(), offered())
  }

  @Test
  fun `what a reset takes away is no deletion`() = phone {
    asset("a")
    file("a", "camera", checksum = "bytes of a")
    completeSync()
    db.write { beginReset() }
    completeSync()
    assertEquals(0L, db.read { long("SELECT count(*) FROM remote_asset") })
    assertEquals(emptyMap<String, Boolean>(), offered())
  }

  @Test
  fun `a file of an album that is not backed up is not offered`() = phone {
    album("other", AlbumSelection.None)
    asset("a", deleted = true)
    file("a", "other", checksum = "bytes of a")
    completeSync()
    assertEquals(emptyMap<String, Boolean>(), offered())
  }

  @Test
  fun `another account's sign-in forgets what the last one deleted`() = phone {
    asset("a")
    file("a", "camera", checksum = "bytes of a")
    completeSync()
    deletedForGood("a")
    db.write { wipeRemote() }
    assertEquals(0L, db.read { long("SELECT count(*) FROM remote_asset_gone") })
  }
}
