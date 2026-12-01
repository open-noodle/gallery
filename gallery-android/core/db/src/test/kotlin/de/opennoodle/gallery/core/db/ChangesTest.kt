package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangesTest {
  private val timelineTables = setOf(
    "remote_asset", "stack", "partner", "shared_space_asset", "shared_space_library", "shared_space_member",
    "shared_space_album_asset", "shared_space_album_link", "shared_space_album_hidden", "device_asset", "device_album",
    "device_album_choice",
  )

  @Test
  fun `the tables a query reads include those of its subqueries`() = world {
    val reads = db.read { MainTimeline(session.account).statements.flatMapTo(HashSet()) { tables(it).reads } }
    assertEquals(timelineTables, reads)
  }

  @Test
  fun `a screen hears of every table the timeline reads, and of no other`() = world {
    asset("theirs", owner = "peer", library = "library", stack = "stack")
    member("space")
    album("camera", camera = true)
    val writes = mapOf<String, suspend () -> Unit>(
      "remote_asset" to { asset("another") },
      "stack" to { stack("stack", "theirs", "peer") },
      "partner" to { partner("partner") },
      "shared_space_asset" to { inSpace("space", "theirs") },
      "shared_space_library" to { linkLibrary("space", "library") },
      "shared_space_member" to { member("space", shown = false) },
      "shared_space_album_asset" to { inAlbum("album", "theirs") },
      "shared_space_album_link" to { linkAlbum("space", "album") },
      "shared_space_album_hidden" to { hide("space", "album") },
      "device_asset" to { file("photo", "camera") },
      "device_album" to { album("second") },
      "device_album_choice" to { album("camera", AlbumSelection.Selected, camera = true) },
    )
    assertEquals(timelineTables, writes.keys)
    watching {
      next()
      for ((table, write) in writes) {
        write()
        runCatching { next() }.onFailure { throw AssertionError("no emission for $table") }
      }
      while (!isQuiet()) continue
      db.write { upsert(RemoteTable.Person, id("p"), 0L, 0L, id(viewer), "P", null, false, false, null, null) }
      assertTrue(isQuiet())
    }
  }

  @Test
  fun `a write that changes no row is no change`() = world {
    asset("a")
    val version = db.version.value
    db.write {
      execute("DELETE FROM person")
      execute("UPDATE remote_asset SET is_favorite = 1 WHERE name = 'nobody'")
      delete(RemoteTable.Stack, id("none"))
      setFavorite(id("a"), false)
      setFavorite(id("not synced"), true)
    }
    assertEquals(version, db.version.value)
    db.write {
      execute("UPDATE remote_asset SET is_favorite = 1 WHERE name = 'nobody'")
      execute("DELETE FROM remote_asset")
      execute("DELETE FROM person")
    }
    assertEquals(setOf("remote_asset"), db.changesSince(version).tables)
  }

  @Test
  fun `a commit counts once, whatever it did`() = world {
    val version = db.version.value
    db.write { for (name in listOf("a", "b", "c")) upsert(RemoteTable.SharedSpaceAsset, id("space"), id(name)) }
    assertEquals(version + 1, db.version.value)
  }

  @Test
  fun `a failed write changes nothing and says nothing`() = world {
    val version = db.version.value
    assertThrows(IllegalStateException::class.java) {
      runBlocking {
        db.write {
          upsert(RemoteTable.SharedSpaceAsset, id("space"), id("a"))
          error("boom")
        }
      }
    }
    assertEquals(version, db.version.value)
    assertEquals(0L, db.read { long("SELECT count(*) FROM shared_space_asset") })
    inSpace("space", "a")
    assertEquals(1L, db.read { long("SELECT count(*) FROM shared_space_asset") })
  }

  @Test
  fun `a cancelled write is rolled back and the next one runs`() = world {
    coroutineScope {
      val started = Channel<Unit>(1)
      val job = launch(Dispatchers.Default) {
        db.write {
          upsert(RemoteTable.SharedSpaceAsset, id("space"), id("a"))
          started.send(Unit)
          delay(60_000)
        }
      }
      started.receive()
      job.cancelAndJoin()
    }
    assertEquals(0L, db.read { long("SELECT count(*) FROM shared_space_asset") })
    inSpace("space", "b")
    assertEquals(1L, db.read { long("SELECT count(*) FROM shared_space_asset") })
  }

  @Test
  fun `a collector that falls behind still learns everything, once`() = world {
    val version = db.version.value
    asset("a")
    member("space")
    asset("b", favorite = true)
    val changes = db.changesSince(version)
    assertEquals(setOf("remote_asset", "shared_space_member"), changes.tables!! - "row_sequence")
    assertNull(changes.retiled)
    repeat(100) { i -> inSpace("space", "asset $i") }
    assertNull(db.changesSince(version).tables)
    assertTrue(db.changesSince(version).touch(setOf("anything")))
    assertEquals(setOf("shared_space_asset"), db.changesSince(db.version.value - 1).tables)
    assertEquals(emptySet<String>(), db.changesSince(db.version.value).tables)
  }

  @Test
  fun `a slow collector holds up no write`() = world {
    coroutineScope {
      val job = launch(Dispatchers.Default) {
        db.observe("SELECT * FROM shared_space_asset") { }.collect { delay(60_000) }
      }
      withTimeout(10_000) { repeat(300) { i -> inSpace("space", "asset $i") } }
      job.cancelAndJoin()
    }
  }

  @Test
  fun `a read sees one commit, and does not wait for a write`() = world {
    asset("a")
    coroutineScope {
      val writing = Channel<Unit>(1)
      val finish = Channel<Unit>(1)
      val write = async(Dispatchers.Default) {
        db.write {
          upsertAssets(
            listOf(RemoteAssetRow(id("b"), id(viewer), World.sha1("b"), "b", "image", "timeline", 0, 0, 0, 0)), id(viewer), 0, zone,
          )
          writing.send(Unit)
          finish.receive()
        }
      }
      writing.receive()
      assertEquals(1L, withTimeout(5_000) { db.read { long("SELECT count(*) FROM remote_asset") } })
      db.read {
        assertEquals(1L, long("SELECT count(*) FROM remote_asset"))
        finish.send(Unit)
        write.await()
        assertEquals(1L, long("SELECT count(*) FROM remote_asset"))
      }
      assertEquals(2L, db.read { long("SELECT count(*) FROM remote_asset") })
    }
  }

  @Test
  fun `a reader cannot write`() = world {
    assertThrows(androidx.sqlite.SQLiteException::class.java) { runBlocking { db.read { execute("DELETE FROM remote_asset") } } }
    assertFalse(db.read { long("SELECT count(*) FROM sync_state") } == 0L)
  }

  @Test
  fun `more reads than readers wait their turn`() = world {
    asset("a")
    coroutineScope {
      val results = List(50) { async(Dispatchers.Default) { db.read { long("SELECT count(*) FROM remote_asset") } } }
      assertEquals(50L, withTimeout(10_000) { results.sumOf { it.await() } })
    }
  }

  @Test
  fun `a failure says which statement it was, a cancellation is left alone`() = world {
    val failure = assertThrows(RuntimeException::class.java) { runBlocking { db.write { execute("INSERT INTO nowhere VALUES (1)") } } }
    // Under assertions coroutines hand out a copy of an exception, with the one thrown as its cause.
    val thrown = generateSequence<Throwable>(failure) { it.cause }.last()
    assertEquals(listOf("INSERT INTO nowhere VALUES (1)"), thrown.suppressed.map { it.message })
    val cancelled = assertThrows(kotlinx.coroutines.CancellationException::class.java) {
      runBlocking { db.read { query("SELECT 1") { throw kotlinx.coroutines.CancellationException("stop") } } }
    }
    assertEquals(0, generateSequence<Throwable>(cancelled) { it.cause }.last().suppressed.size)
  }
}
