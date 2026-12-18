package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupSummary
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceFile
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashResult
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.Pass
import de.opennoodle.gallery.core.api.PlaybackStyle
import de.opennoodle.gallery.core.db.World.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a scan and the hasher ask of the database. Their own rules are core:media's. */
class DeviceStoreTest {
  private val volume = "external_primary"
  private val v1 = "v1"

  private fun file(
    id: Long, name: String = "$id.jpg", bucket: String = "camera", size: Long = 10, modified: Long = 1_000, created: Long = id * 1_000,
    present: Boolean = true, generation: Long = 1,
  ) = DeviceFile(
    id, bucket, if (bucket == "root") null else bucket, bucket == "camera", name, ".jpg", DeviceFileType.Image, PlaybackStyle.Image,
    FileVersion(size, modified, generation), created, 4, 3, null, 0, false, present,
  )

  private class On(val world: World) {
    val db get() = world.db
    val store = DeviceStore(world.db) { world.zone }
    val account = world.session.account

    suspend fun names() = db.read { query("SELECT name FROM device_asset ORDER BY name") { it.text(0) } }
    suspend fun unavailable() = db.read { query("SELECT name FROM device_asset WHERE available = 0 ORDER BY name") { it.text(0) } }
    suspend fun queue(now: Long = 0, limit: Int = 10, except: Set<Long> = emptySet()) = store.hashQueue(account, now, limit, except)
    suspend fun ids(now: Long = 0) = queue(now).map { it.key.id }
    suspend fun counts() = store.hashCounts(account).first()
    suspend fun albums() = store.albums(account).first()
  }

  private fun store(block: suspend On.() -> Unit) = world { On(this).block() }

  @Test
  fun `a chunk is stored with how far the pass has come`() = store {
    val pass = Pass(Checkpoint(v1, 7), 2)
    store.put(volume, v1, listOf(file(3), file(2)), pass)
    assertEquals(pass, store.pass(volume))
    assertEquals(null, store.checkpoint(volume))
    val next = Pass(Checkpoint(v1, 7), 1)
    store.put(volume, v1, listOf(file(1)), next)
    assertEquals(next, store.pass(volume))
    store.put(volume, v1, emptyList())
    assertEquals(next, store.pass(volume))
  }

  @Test
  fun `finishing stores the checkpoint, ends the pass and sweeps what is not there any more`() = store {
    store.put(volume, v1, listOf(file(1), file(2), file(3)), Pass(Checkpoint(v1, 7), 1))
    store.put("card", v1, listOf(file(9)))
    store.finish(volume, Checkpoint(v1, 7), longArrayOf(1, 3, 50), MediaAccess.Full)
    assertEquals(listOf("1.jpg", "3.jpg", "9.jpg"), names())
    assertEquals(Checkpoint(v1, 7), store.checkpoint(volume))
    assertEquals(null, store.pass(volume))
    assertEquals(null, store.checkpoint("card"))
  }

  @Test
  fun `under partial access nothing is deleted, only marked, and a later look brings it back`() = store {
    store.put(volume, v1, listOf(file(1), file(2)))
    // Versions of different volumes are not told apart by their text.
    store.put("card", v1, listOf(file(9)))
    store.finish(volume, Checkpoint(v1, 7), longArrayOf(1), MediaAccess.Partial)
    assertEquals(listOf("1.jpg", "2.jpg", "9.jpg"), names())
    assertEquals(listOf("2.jpg"), unavailable())
    assertEquals(listOf(1L), store.available(volume, v1).toList())
    store.put(volume, v1, listOf(file(2)))
    assertEquals(emptyList<String>(), unavailable())
  }

  @Test
  fun `rows of another version of the store go with a full look and stay with a partial one`() = store {
    // The other one's id means another file now.
    store.put(volume, v1, listOf(file(1), file(8, name = "2.jpg")))
    store.put(volume, "v2", listOf(file(8, name = "1.jpg")))
    assertEquals(listOf(8L), store.available(volume, "v2").toList())
    store.finish(volume, Checkpoint("v2", 1), longArrayOf(8), MediaAccess.Partial)
    assertEquals(listOf("2.jpg"), unavailable())
    store.finish(volume, Checkpoint("v2", 1), longArrayOf(8), MediaAccess.Full)
    assertEquals(listOf("1.jpg"), names())
  }

  @Test
  fun `a row without a file updates what is known and adds nothing`() = store {
    store.put(volume, v1, listOf(file(1)))
    store.put(volume, v1, listOf(file(1, present = false), file(2, present = false)))
    assertEquals(listOf("1.jpg"), names())
    assertEquals(listOf("1.jpg"), unavailable())
  }

  @Test
  fun `albums are counted, the camera first, and one without files stays while somebody chose it`() = store {
    val none = DeviceAlbumId(volume, "none")
    store.put(volume, v1, listOf(file(1), file(2), file(3, bucket = "trip"), file(4, bucket = "none"), file(5, bucket = "root")))
    store.choose(account, mapOf(DeviceAlbumId(volume, "trip") to AlbumSelection.Excluded, none to AlbumSelection.Selected))
    store.choose(account, mapOf(none to AlbumSelection.None))
    assertEquals(
      listOf("camera 2 Selected 2 true", "null 1 None 5 false", "none 1 None 4 false", "trip 1 Excluded 3 false"),
      albums().map { "${it.name} ${it.count} ${it.selection} ${it.newest?.id} ${it.isShown}" },
    )
    store.finish(volume, Checkpoint(v1, 1), longArrayOf(1), MediaAccess.Full)
    assertEquals(listOf("camera 1", "trip 0"), albums().map { "${it.name} ${it.count}" })
    assertEquals(null, albums()[1].newest)
    assertEquals(0L, albums()[1].bytes)
  }

  @Test
  fun `whoever watches the albums learns when one loses its files`() = store {
    store.put(volume, v1, listOf(file(1), file(2)))
    val counts = Channel<List<Int>>(Channel.UNLIMITED)
    coroutineScope {
      val watching = launch(Dispatchers.Default) { store.albums(account).collect { albums -> counts.send(albums.map { it.count }) } }
      assertEquals(listOf(2), counts.receive())
      store.finish(volume, Checkpoint(v1, 1), longArrayOf(1), MediaAccess.Full)
      assertEquals(listOf(1), counts.receive())
      watching.cancelAndJoin()
    }
  }

  @Test
  fun `a choice is the account's, and before anyone signed in there is none`() = store {
    store.put(volume, v1, listOf(file(1)))
    store.choose(account, mapOf(DeviceAlbumId(volume, "camera") to AlbumSelection.Excluded))
    assertEquals(false, albums().single().isShown)
    assertEquals(AlbumSelection.None to true, store.albums(null).first().single().let { it.selection to it.isShown })
    assertEquals("the camera, for one who chose nothing", AlbumSelection.Selected to true, store.albums(account.copy(local = "elsewhere")).first().single().let { it.selection to it.isShown })
  }

  @Test
  fun `a card that is out is missing, its files are kept, and nothing of it is planned or hashed`() = store {
    store.put(volume, v1, listOf(file(1)))
    store.put("card", v1, listOf(file(2)))
    for (volume in listOf(volume, "card")) store.choose(account, mapOf(DeviceAlbumId(volume, "camera") to AlbumSelection.Selected))
    world.completeSync()
    assertEquals(setOf("card"), store.setMounted(setOf(volume)))
    assertEquals(listOf(1L), ids())
    assertEquals(listOf(1L), (db.read { backupWork(world.session, limit = 9, hashedOnly = false) } as BackupWork.Page).items.map { it.device.id })
    assertEquals(1, (db.read { backupSummary(world.session) } as BackupSummary.Known).counts.total)
    assertEquals(listOf(true, false), albums().sortedBy { it.id.volume != volume }.map { it.mounted })
    assertEquals(listOf("1.jpg", "2.jpg"), names())
    assertEquals(emptySet<String>(), store.setMounted(setOf(volume, "card", "new")))
    assertEquals(listOf(2L, 1L), ids())
  }

  @Test
  fun `what cannot be read now is neither planned nor counted nor hashed`() = store {
    store.put(volume, v1, listOf(file(1), file(2)))
    store.choose(account, mapOf(DeviceAlbumId(volume, "camera") to AlbumSelection.Selected))
    world.completeSync()
    store.finish(volume, Checkpoint(v1, 1), longArrayOf(1), MediaAccess.Partial)
    assertEquals(listOf(1L), ids())
    assertEquals(listOf(1L), (db.read { backupWork(world.session, limit = 9, hashedOnly = false) } as BackupWork.Page).items.map { it.device.id })
    assertEquals(1, (db.read { backupSummary(world.session) } as BackupSummary.Known).counts.total)
    assertEquals(1, counts().waiting)
    assertEquals(1, albums().single().count)
  }

  @Test
  fun `what sync could not read holds the plan only where it decides about own photos, and nothing unavailable is in it either way`() = store {
    store.put(volume, v1, listOf(file(1), file(2)))
    store.choose(account, mapOf(DeviceAlbumId(volume, "camera") to AlbumSelection.Selected))
    store.finish(volume, Checkpoint(v1, 1), longArrayOf(1), MediaAccess.Partial)
    suspend fun held(decides: Boolean) = db.write { completeSync(world.session, 1, HeldBack(mapOf("AssetV9" to decides), emptySet())) }
    held(decides = true)
    assertEquals(BackupWork.Checking, db.read { backupWork(world.session, limit = 9, hashedOnly = false) })
    assertEquals(BackupSummary.Checking, db.read { backupSummary(world.session) })
    held(decides = false)
    assertEquals(listOf(1L), (db.read { backupWork(world.session, limit = 9, hashedOnly = false) } as BackupWork.Page).items.map { it.device.id })
    assertEquals(1, (db.read { backupSummary(world.session) } as BackupSummary.Known).counts.total)
  }

  @Test
  fun `the newest photos of albums that show are hashed first, rechecks last`() = store {
    store.put(volume, v1, listOf(file(1), file(2), file(3, bucket = "other"), file(4)))
    store.storeHashes(listOf(queue().first { it.key.id == 4L } to HashResult.Hashed(sha1("d"))))
    store.put(volume, v1, listOf(file(4, generation = 2)))
    assertEquals(listOf(2L, 1L, 4L), ids())
    assertEquals(listOf(2L), queue(limit = 1).map { it.key.id })
    assertEquals(listOf(1L, 4L), queue(except = setOf(queue().first().row)).map { it.key.id })
    store.choose(account, mapOf(DeviceAlbumId(volume, "camera") to AlbumSelection.Excluded, DeviceAlbumId(volume, "other") to AlbumSelection.Selected))
    assertEquals(listOf(3L), ids())
  }

  @Test
  fun `a failed file waits, is counted, and is not in the way of others`() = store {
    store.put(volume, v1, listOf(file(1), file(2)))
    val job = queue().first()
    store.storeHashes(listOf(job to HashResult.Failed(HashFailure.Changing, retryAt = 500, giveUp = false)))
    assertEquals(listOf(1L), ids(now = 499))
    assertEquals(listOf(2L, 1L), ids(now = 500))
    assertEquals(1, queue(now = 500).first().attempts)
    assertEquals(500L, store.nextRetry(account))
    assertEquals(HashCounts(0, 1, 0, mapOf(HashFailure.Changing to 1)), counts())
    store.storeHashes(listOf(queue(now = 500).first() to HashResult.Hashed(sha1("b"))))
    assertEquals(HashCounts(1, 1, 0, emptyMap()), counts())
    assertEquals(null, store.nextRetry(account))
  }

  @Test
  fun `a clock that was set back does not make it wait for ever`() = store {
    store.put(volume, v1, listOf(file(1)))
    store.storeHashes(listOf(queue().first() to HashResult.Failed(HashFailure.Stalled, retryAt = 10 * LONGEST_WAIT, giveUp = false)))
    assertEquals(listOf(1L), ids(now = 0))
    assertEquals(emptyList<Long>(), ids(now = 9 * LONGEST_WAIT))
  }

  @Test
  fun `one that is given up is unreadable, and hashed all the same once it can be read`() = store {
    store.put(volume, v1, listOf(file(1)))
    store.choose(account, mapOf(DeviceAlbumId(volume, "camera") to AlbumSelection.Selected))
    world.completeSync()
    store.storeHashes(listOf(queue().first() to HashResult.Failed(HashFailure.Unreadable, retryAt = 500, giveUp = true)))
    assertEquals(1, (db.read { backupSummary(world.session) } as BackupSummary.Known).counts.unreadable)
    assertEquals(emptyList<Long>(), ids(now = 499))
    store.storeHashes(listOf(queue(now = 500).single() to HashResult.Hashed(sha1("a"))))
    assertEquals(HashCounts(1, 0, 0, emptyMap()), counts())
  }

  @Test
  fun `failed files are tried again when the user asks, or when they were edited`() = store {
    store.put(volume, v1, listOf(file(1), file(2)))
    for (job in queue()) store.storeHashes(listOf(job to HashResult.Failed(HashFailure.Unreadable, retryAt = 500, giveUp = true)))
    store.put(volume, v1, listOf(file(1, size = 11)))
    assertEquals(listOf(1L), ids())
    assertEquals(0, queue().single().attempts)
    store.retryFailed()
    assertEquals(listOf(2L, 1L), ids())
    assertEquals(HashCounts(0, 2, 0, emptyMap()), counts())
  }

  @Test
  fun `a failure of a version that is gone says nothing about the one there is`() = store {
    store.put(volume, v1, listOf(file(1)))
    val job = queue().single()
    store.put(volume, v1, listOf(file(1, size = 11)))
    store.storeHashes(listOf(job to HashResult.Failed(HashFailure.Unreadable, retryAt = 500, giveUp = true)))
    assertEquals(listOf(1L), ids())
  }

  @Test
  fun `a recheck that cannot be read keeps the checksum`() = store {
    store.put(volume, v1, listOf(file(1)))
    store.storeHashes(listOf(queue().single() to HashResult.Hashed(sha1("a"))))
    store.put(volume, v1, listOf(file(1, generation = 2)))
    store.storeHashes(listOf(queue().single() to HashResult.Failed(HashFailure.Unreadable, retryAt = 500, giveUp = true)))
    assertEquals(HashCounts(0, 0, 1, emptyMap()), counts())
    assertEquals(1L, db.read { long("SELECT count(*) FROM device_asset WHERE checksum IS NOT NULL") })
  }

  @Test
  fun `a failure follows its file when the row key changes`() = store {
    store.put(volume, v1, listOf(file(1)))
    store.storeHashes(listOf(queue().single() to HashResult.Hashed(sha1("a"))))
    world.asset("remote", checksum = "a")
    store.put(volume, v1, listOf(file(1, generation = 2)))
    val recheck = queue().single()
    store.storeHashes(listOf(recheck to HashResult.Failed(HashFailure.Stalled, retryAt = 500, giveUp = false)))
    store.put(volume, v1, listOf(file(1, size = 11, generation = 3)))
    assertTrue(queue().single().row != recheck.row)
    assertEquals(0, queue().single().attempts)
  }

  @Test
  fun `the uploader stores what it read, unless the file has changed`() = store {
    store.put(volume, v1, listOf(file(1)))
    val key = DeviceKey(volume, v1, 1)
    assertFalse(store.storeChecksum(key, FileVersion(11, 1_000, 1), sha1("a")))
    assertFalse(store.storeChecksum(DeviceKey(volume, "v2", 1), FileVersion(10, 1_000, 1), sha1("a")))
    val before = db.read { long("SELECT row_key FROM device_asset") }
    assertTrue(store.storeChecksum(key, FileVersion(10, 1_000, 1), sha1("a")))
    world.asset("remote", checksum = "a")
    assertEquals(before, db.read { long("SELECT row_key FROM remote_asset") })
    store.rememberUploaded(key, sha1("a"))
    store.put(volume, v1, listOf(file(1, size = 11)))
    assertEquals(1L, db.read { long("SELECT count(*) FROM device_asset WHERE previous_checksum = x'${sha1("a").joinToString("") { "%02x".format(it) }}'") })
  }

  @Test
  fun `a scan that found nothing new writes nothing but the checkpoint`() = store {
    store.put(volume, v1, listOf(file(1), file(2)))
    store.finish(volume, Checkpoint(v1, 1), longArrayOf(1, 2), MediaAccess.Full)
    val version = db.version.value
    store.put(volume, v1, listOf(file(1), file(2)))
    store.setMounted(setOf(volume))
    store.finish(volume, Checkpoint(v1, 2), longArrayOf(1, 2), MediaAccess.Full)
    assertEquals(setOf("device_volume"), db.changesSince(version).tables)
  }
}
