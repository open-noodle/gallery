package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupSummary
import de.opennoodle.gallery.core.api.BackupWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A whole stream of which a part could not be read. */
class HeldTest {
  private val details = HeldBack(mapOf("PartnerAssetV2" to false), setOf(RemoteTable.RemoteAsset))
  private val own = HeldBack(mapOf("AssetV2" to true), setOf(RemoteTable.RemoteAsset))

  private suspend fun World.complete(held: HeldBack) = db.write { completeSync(session, 5, held) }

  private suspend fun World.waiting() = (db.read { backupWork(session, limit = 10) } as? BackupWork.Page)?.items?.map { it.name }

  private suspend fun World.counts() = (db.read { backupSummary(session) } as? BackupSummary.Known)?.counts

  @Test
  fun `in a resync what it may have brought stays visible, and the rest goes`() = world {
    asset("stale")
    member("space")
    completeSync()
    db.write { beginReset() }
    complete(details)
    assertEquals(listOf("stale"), timeline())
    assertEquals(0L, db.read { long("SELECT count(*) FROM shared_space_member") })
    assertEquals(1L, db.read { long("SELECT resetting FROM sync_state") })
    assertEquals(5L, db.read { completedAt(session) })
    completeSync()
    assertEquals(emptyList<String>(), timeline())
    assertEquals(0L, db.read { long("SELECT resetting FROM sync_state") })
  }

  @Test
  fun `a resync that brought everything back is finished, whatever is held`() = world {
    asset("a")
    completeSync()
    db.write { beginReset() }
    asset("a")
    complete(details)
    assertEquals(0L, db.read { long("SELECT resetting FROM sync_state") })
  }

  /** The plan is open and stale rows are still here: both at once was impossible before. */
  @Test
  fun `a stale copy is none, neither waiting nor backed up nor in the trash`() = world {
    album("camera", AlbumSelection.Selected, camera = true)
    for (name in listOf("there", "stale", "stale in the trash")) file(name, "camera")
    asset("there")
    asset("stale")
    asset("stale in the trash", deleted = true)
    completeSync()
    assertEquals(2 to 1, counts()!!.let { it.backedUp to it.inServerTrash })
    db.write { beginReset() }
    asset("there")
    complete(details)
    assertEquals(listOf(1, 0, 2), counts()!!.let { listOf(it.backedUp, it.inServerTrash, it.waiting) })
    assertEquals(setOf("stale", "stale in the trash"), waiting()!!.toSet())
  }

  @Test
  fun `the plan waits only for what decides about the viewer's photos`() = world {
    album("camera", AlbumSelection.Selected, camera = true)
    file("photo", "camera")
    complete(own)
    assertFalse(db.read { isComplete(session) })
    assertNull(waiting())
    assertNull(counts())
    assertNotNull("the stream was whole all the same", db.read { completedAt(session) })
    complete(details)
    assertEquals(listOf("photo"), waiting())
    complete(HeldBack(own.types + details.types, own.keep))
    assertNull(waiting())
    complete(HeldBack.Nothing)
    assertEquals(listOf("photo"), waiting())
  }

  @Test
  fun `an album that may be in what is held keeps its link`() = world {
    suspend fun linked() = db.read { long("SELECT count(*) FROM device_album_link") }
    db.write {
      linkAlbum(session.account, "external_primary", "camera", id("album"))
      upsert(RemoteTable.RemoteAlbum, id("album"), "album", "", 0L, 0L, null, true, "desc")
    }
    completeSync()
    db.write { delete(RemoteTable.RemoteAlbum, id("album")) }
    complete(HeldBack(mapOf("AlbumV2" to false), setOf(RemoteTable.RemoteAlbum)))
    assertEquals(1L, linked())
    complete(details)
    assertEquals(0L, linked())
  }

  @Test
  fun `what is held is of the last whole stream, and of this account`() = world {
    complete(own)
    assertEquals(mapOf("AssetV2" to true), db.read { heldTypes() })
    complete(details)
    assertEquals(mapOf("PartnerAssetV2" to false), db.read { heldTypes() })
    db.write { wipeRemote() }
    assertEquals(emptyMap<String, Boolean>(), db.read { heldTypes() })
    assertNull(db.read { completedAt(session) })
    assertFalse(db.read { isComplete(session) })
  }

  @Test
  fun `a reset takes the plan back, also while something is held`() = world {
    complete(details)
    assertTrue(db.read { isComplete(session) })
    db.write { beginReset() }
    assertFalse(db.read { isComplete(session) })
    assertNull(db.read { completedAt(session) })
    complete(details)
    assertTrue(db.read { isComplete(session) })
  }
}
