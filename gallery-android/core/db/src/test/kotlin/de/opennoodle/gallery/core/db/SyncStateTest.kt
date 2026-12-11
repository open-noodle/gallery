package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.model.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncStateTest {
  private suspend fun World.rows(table: RemoteTable) = db.read { long("SELECT count(*) FROM ${table.table}") }

  @Test
  fun `a reset keeps everything visible until the resync is complete`() = world {
    member("space")
    asset("kept")
    asset("gone")
    asset("theirs", owner = "peer")
    inSpace("space", "theirs")
    completeSync()
    val before = timeline().sorted()
    db.write { beginReset() }
    assertEquals(before, timeline().sorted())
    asset("kept")
    asset("new")
    assertEquals(before + "new", timeline().sortedBy { if (it == "new") "z" else it })
    // gone, theirs, the membership and the link.
    assertEquals(4, completeSync())
    assertEquals(listOf("kept", "new"), timeline().sorted())
    assertEquals(0L, rows(RemoteTable.SharedSpaceMember))
  }

  @Test
  fun `a second reset on the way starts over`() = world {
    asset("a")
    asset("b")
    db.write { beginReset() }
    asset("a")
    db.write { beginReset() }
    asset("b")
    completeSync()
    assertEquals(listOf("b"), timeline())
  }

  @Test
  fun `every remote table is swept, and every one is wiped`() = world {
    suspend fun fill() = db.write {
      for (table in RemoteTable.entries) {
        if (table == RemoteTable.RemoteAsset) continue
        val values = table.columns.map { column ->
          when (column.kind) {
            Kind.Id -> id("id")
            Kind.Text, Kind.Enum -> "text"
            Kind.Json -> "{}"
            Kind.Int, Kind.Day, Kind.Time -> 1L
            Kind.Real -> 1.0
            Kind.Bool -> true
            Kind.Bytes -> ByteArray(1)
          }
        }
        upsert(table, *values.toTypedArray())
      }
    }
    fill()
    asset("asset")
    for (table in RemoteTable.entries) assertEquals(table.table, 1L, rows(table))
    db.write { beginReset() }
    for (table in RemoteTable.entries) assertEquals(table.table, 1L, db.read { long("SELECT count(*) FROM ${table.table} WHERE mark < $MARK") })
    fill()
    asset("asset")
    for (table in RemoteTable.entries) assertEquals(table.table, 0L, db.read { long("SELECT count(*) FROM ${table.table} WHERE mark < $MARK") })
    db.write { beginReset() }
    assertEquals(RemoteTable.entries.size, completeSync())
    for (table in RemoteTable.entries) assertEquals(table.table, 0L, rows(table))
    fill()
    asset("asset")
    db.write { wipeRemote() }
    for (table in RemoteTable.entries) assertEquals(table.table, 0L, rows(table))
  }

  @Test
  fun `a sync without a reset removes nothing`() = world {
    asset("a")
    completeSync()
    assertEquals(0, completeSync())
    assertEquals(listOf("a"), timeline())
  }

  @Test
  fun `a reset and a wipe touch no device table`() = world {
    album("camera", AlbumSelection.Selected, camera = true)
    file("photo", "camera")
    suspend fun device() = db.read {
      listOf("device_asset", "device_album", "device_album_choice").map { query("SELECT * FROM $it") { r -> r.value(0) to r.value(1).toString().take(3) } }
    }
    val before = device()
    db.write {
      beginReset()
      wipeRemote()
    }
    assertEquals(before, device())
  }

  @Test
  fun `another account's rows go before its first stream`() = world {
    asset("mine")
    completeSync()
    val other = Session(session.account.copy(userId = id("someone else")), 2)
    db.write { startSession(other) }
    assertEquals(0L, rows(RemoteTable.RemoteAsset))
    assertFalse(db.read { isComplete(other) })
  }

  @Test
  fun `the same account signed in again keeps its rows, and they are stale`() = world {
    asset("kept")
    asset("deleted while signed out")
    completeSync()
    val again = session.copy(generation = 2)
    db.write { startSession(again) }
    assertEquals(2, timeline().size)
    assertFalse(db.read { isComplete(session) })
    asset("kept")
    db.write { completeSync(again, 0) }
    assertEquals(listOf("kept"), timeline())
    assertTrue(db.read { isComplete(again) })
  }

  @Test
  fun `the same session starting again, as after a restart, changes nothing`() = world {
    asset("a")
    completeSync()
    val version = db.version.value
    db.write { startSession(session) }
    assertEquals(version, db.version.value)
    assertTrue(db.read { isComplete(session) })
  }

  @Test
  fun `complete is per session, and a reset takes it back`() = world {
    assertFalse(db.read { isComplete(session) })
    completeSync()
    assertTrue(db.read { isComplete(session) })
    assertFalse(db.read { isComplete(session.copy(generation = 2)) })
    assertFalse(db.read { isComplete(session.copy(account = session.account.copy(local = "x"))) })
    db.write { beginReset() }
    assertFalse(db.read { isComplete(session) })
    db.write { wipeRemote() }
    assertFalse(db.read { isComplete(session) })
  }

  @Test
  fun `a late completion of an ended session is refused`() = world {
    db.write { startSession(session.copy(generation = 2)) }
    assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { completeSync() } }
  }
}
