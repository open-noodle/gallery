package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lists behind the counts, and what the user can do with one photo of them. */
class ListsTest : BackupTest() {
  private fun bytes(content: String) = content.encodeToByteArray()

  private fun refuse(vararg names: String) = onUploads { request ->
    if (names.any { it in request.body!!.utf8() }) MockResponse.Builder().code(413).build() else null
  }

  private suspend fun App.item(name: String) = BackupGroup.entries.flatMap { all(it) }.single { it.item.name == name }.item

  private suspend fun App.failed() = all(BackupGroup.Failed).associate { it.item.name to it.reason!!::class.simpleName }

  @Test
  fun `every photo is in the list of its count`() = app {
    val names = listOf("backed up", "locked", "trashed", "duplicate", "attention", "large", "unreadable", "unhashed", "new", "left")
    for (name in names) {
      phone.add("$name.jpg", content = name)
      phone.now += 1
    }
    phone.add("scan.tif")
    cloud.store(me, bytes("backed up"))
    cloud.change(cloud.store(me, bytes("locked"))) { visibility = "locked" }
    val trashed = cloud.store(me, bytes("trashed"))
    cloud.change(trashed) { this.trashed = true }
    val kept = cloud.store(me, bytes("kept"))
    cloud.resolve(kept, cloud.store(me, bytes("duplicate")))
    val keptInTrash = cloud.store(me, bytes("kept in trash"))
    cloud.resolve(keptInTrash, cloud.store(me, bytes("attention")))
    cloud.change(keptInTrash) { this.trashed = true }
    setUp(me)
    refuse("large", "left", "new", "unhashed", "unreadable")
    backUp()
    engine.leaveOut(listOf(item("left.jpg")))
    engine.retry(listOf(item("new.jpg").device, item("unhashed.jpg").device))
    db.write {
      execute("UPDATE device_asset SET state = 'unreadable', checksum = NULL WHERE name = 'unreadable.jpg'")
      execute("UPDATE device_asset SET state = 'pending', checksum = NULL WHERE name = 'unhashed.jpg'")
    }
    assertEquals(
      mapOf(
        BackupGroup.Waiting to listOf("new.jpg", "unhashed.jpg"), BackupGroup.Failed to listOf("large.jpg", "unreadable.jpg"),
        BackupGroup.KeptAsDuplicate to listOf("duplicate.jpg"), BackupGroup.NeedsAttention to listOf("attention.jpg"),
        BackupGroup.InServerTrash to listOf("trashed.jpg"), BackupGroup.NotSupported to listOf("scan.tif"), BackupGroup.LeftOut to listOf("left.jpg"),
      ),
      lists(),
    )
    assertEquals(mapOf("large.jpg" to "TooLarge", "unreadable.jpg" to "Unreadable"), failed())
    assertEquals(listOf("Next", "Hashing"), all(BackupGroup.Waiting).map { it.reason!!::class.simpleName })
    assertEquals(
      listOf(trashed.id, kept.id, keptInTrash.id),
      listOf(BackupGroup.InServerTrash, BackupGroup.KeptAsDuplicate, BackupGroup.NeedsAttention).map { "${all(it).single().remote}" },
    )
  }

  @Test
  fun `one that failed can be tried again by itself, at once`() = app {
    phone.add("large.jpg")
    phone.add("huge.jpg")
    setUp(me)
    refuse("large", "huge")
    backUp()
    assertEquals(setOf("large.jpg", "huge.jpg"), failed().keys)
    cloud.before = { null }
    engine.retry(listOf(item("large.jpg").device))
    assertDone(1, run())
    assertEquals(listOf("large.jpg"), names())
    assertEquals(setOf("huge.jpg"), failed().keys)
    engine.retryFailed()
    assertDone(1, run())
    assertEquals(emptyMap<BackupGroup, List<String>>(), lists())
  }

  @Test
  fun `what is left out is neither failed nor tried, and nothing says that it is backed up`() = app {
    phone.add("large.jpg")
    phone.add("fine.jpg")
    setUp(me)
    refuse("large")
    backUp()
    engine.leaveOut(listOf(item("large.jpg")))
    install.clock += 30L * 86_400_000
    cloud.before = { null }
    assertDone(0, run())
    assertEquals(mapOf(BackupGroup.LeftOut to listOf("large.jpg")), lists())
    assertEquals("why it failed stays said", "TooLarge", all(BackupGroup.LeftOut).single().reason!!::class.simpleName)
    assertEquals(listOf(1, 1, 0, 1), totals().run { listOf(total, backedUp, waiting, leftOut) })
    // Nor with everything that failed, nor in another process.
    engine.retryFailed()
    assertDone(0, run())
    install.clock += 60L * 86_400_000
    install.crash()
    App(install, cloud.address).use { next ->
      assertDone(0, next.run())
      assertEquals(1, next.status().totals!!.leftOut)
      // Until the user wants it after all.
      next.engine.retry(next.engine.photos(BackupGroup.LeftOut, null, 10).photos.map { it.item.device })
      assertDone(1, next.run())
      assertEquals(0, next.status().totals!!.leftOut)
    }
    assertEquals(setOf("fine.jpg", "large.jpg"), names().toSet())
  }

  @Test
  fun `one left out that never failed is said to be left out, not to have failed`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    engine.leaveOut(listOf(item("a.jpg")))
    assertEquals(mapOf(BackupGroup.LeftOut to listOf("a.jpg")), lists())
    assertNull(all(BackupGroup.LeftOut).single().reason)
    assertEquals(0 to 1, totals().run { keptOff to leftOut })
    assertDone(0, run())
    engine.retry(listOf(item("a.jpg").device))
    assertDone(1, run())
  }

  @Test
  fun `one that cannot be read can be left out too`() = app {
    phone.add("broken.jpg")
    setUp(me)
    scan()
    db.write { execute("UPDATE device_asset SET state = 'unreadable'") }
    syncs()
    assertEquals(mapOf(BackupGroup.Failed to listOf("broken.jpg")), lists())
    engine.leaveOut(listOf(item("broken.jpg")))
    assertEquals(mapOf(BackupGroup.LeftOut to listOf("broken.jpg")), lists())
    assertEquals("this one could not be read", PhotoReason.Unreadable, all(BackupGroup.LeftOut).single().reason)
    assertEquals(0, totals().total)
    engine.retry(listOf(item("broken.jpg").device))
    assertEquals(mapOf(BackupGroup.Waiting to listOf("broken.jpg")), lists())
  }

  @Test
  fun `only that version is left out, and one that is asked for is not any more`() = app {
    val photo = phone.add("a.jpg")
    phone.add("b.jpg")
    setUp(me)
    refuse("a.jpg", "b.jpg")
    backUp()
    engine.leaveOut(listOf(item("a.jpg"), item("b.jpg")))
    cloud.before = { null }
    phone.now += 60
    phone.edit(photo, "another one")
    assertEquals(1, backUp().uploaded)
    assertEquals(listOf("a.jpg"), names())
    engine.request(listOf(item("b.jpg").device))
    assertEquals(1, run().uploaded)
    assertEquals(emptyMap<BackupGroup, List<String>>(), lists())
  }

  @Test
  fun `trying everything again touches nothing that was left out`() = app {
    phone.add("left.jpg")
    phone.add("failed.jpg")
    setUp(me)
    refuse("left", "failed")
    backUp()
    engine.leaveOut(listOf(item("left.jpg")))
    val keys = listOf("left.jpg", "failed.jpg").map { Source.Device(item(it).device) }
    val (left, failed) = journal.attempts(account, keys).map { it!! }
    assertTrue(left.ignored && left.tries > 0 && left.failedAt > 0)
    engine.retryFailed()
    val (leftNow, failedNow) = journal.attempts(account, keys).map { it!! }
    assertEquals("as it was", left, leftNow)
    assertEquals(listOf(0L, 0L, 0L), listOf(failedNow.tries.toLong(), failedNow.failedAt, failedNow.nextAt))
    assertTrue(failed.tries > 0)
  }

  @Test
  fun `an edit of one that was left out fails like any other`() = app {
    val photo = phone.add("a.jpg")
    setUp(me)
    refuse("a.jpg")
    backUp()
    engine.leaveOut(listOf(item("a.jpg")))
    phone.now += 60
    phone.edit(photo, "another one")
    index()
    assertEquals(mapOf(BackupGroup.Waiting to listOf("a.jpg")), lists())
    run()
    assertEquals(mapOf(BackupGroup.Failed to listOf("a.jpg")), lists())
  }

  @Test
  fun `one that is asked for is not left out, also before it can go`() = app {
    phone.add("a.jpg")
    setUp(me)
    refuse("a.jpg")
    backUp()
    engine.leaveOut(listOf(item("a.jpg")))
    conditions.network.value = NetworkKind.None
    engine.request(listOf(item("a.jpg").device))
    assertEquals(mapOf(BackupGroup.Waiting to listOf("a.jpg")), lists())
  }

  @Test
  fun `one that keeps changing is failing at whatever version it is`() = app {
    val photo = phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    val old = item("a.jpg")
    journal.failed(account, Source.Device(old.device), old.version, Sha1(old.sha1!!), AttemptPhase.Failed, AttemptError.Changed, null, install.clock) { _, _ -> 60_000 }
    phone.now += 60
    phone.edit(photo, "another one")
    index()
    assertEquals(mapOf(BackupGroup.Failed to listOf("a.jpg")), lists())
    assertEquals(mapOf("a.jpg" to "Changed"), failed())
  }

  @Test
  fun `a deselected album takes its photos out of every list`() = app {
    phone.add("large.jpg")
    phone.add("left.jpg")
    setUp(me)
    refuse("large", "left")
    backUp()
    engine.leaveOut(listOf(item("left.jpg")))
    choose(Phone.CAMERA, AlbumSelection.None)
    assertEquals(emptyMap<BackupGroup, List<String>>(), lists())
  }

  @Test
  fun `the status says that it runs, and that it ended with nothing left to do`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    assertFalse(status().running || status().leftForNow)
    val sent = MutableStateFlow(false)
    val go = MutableStateFlow(false)
    onStep = { step ->
      if (step == "upload: before") {
        sent.value = true
        go.first { it }
      }
    }
    val run = scope.async { run() }
    sent.first { it }
    assertTrue(status().running)
    go.value = true
    run.await()
    assertFalse(status().running)
    assertTrue(status().leftForNow)
    conditions.network.value = NetworkKind.None
    run()
    assertFalse(status().leftForNow)
  }

  @Test
  fun `checking every photo tells how far it is and is remembered`() = app {
    phone.add("a.jpg")
    phone.add("b.jpg")
    setUp(me)
    backUp()
    assertNull(status().verifiedAt)
    val seen = ArrayList<VerifyProgress>()
    assertFalse((engine.verify(seen::add) as VerifyOutcome.Checked).result.resynced)
    assertEquals(listOf(VerifyProgress.Syncing, VerifyProgress.Checking(2)), seen)
    assertEquals(install.clock, status().verifiedAt)
    // The server lost one and no sync says so.
    cloud.restore { it.name == "a.jpg" }
    me.sync.remove("X", SyncServerModel.data()) { _, row -> cloud.assets.keys.none { it in "$row" } }
    me.sync.forgetDeletions()
    seen.clear()
    assertTrue((engine.verify(seen::add) as VerifyOutcome.Checked).result.resynced)
    assertEquals(VerifyProgress.LoadingAgain, seen.last())
  }
}
