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
import org.junit.Assert.assertNotNull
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
  fun `one that cannot be read can be left out too`() = app {
    phone.add("broken.jpg")
    setUp(me)
    scan()
    db.write { execute("UPDATE device_asset SET state = 'unreadable'") }
    syncs()
    assertEquals(mapOf(BackupGroup.Failed to listOf("broken.jpg")), lists())
    engine.leaveOut(listOf(item("broken.jpg")))
    assertEquals(mapOf(BackupGroup.LeftOut to listOf("broken.jpg")), lists())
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
  fun `backup worked when something was uploaded or nothing was left`() = app {
    phone.add("a.jpg")
    setUp(me)
    syncs()
    run()
    assertNull("nothing was there to back up", status().backedUpAt)
    refuse("a.jpg")
    backUp()
    assertNull("it failed", status().backedUpAt)
    cloud.before = { null }
    install.clock += 1
    engine.retryFailed()
    run()
    val uploaded = assertNotNull(status().backedUpAt).let { status().backedUpAt!! }
    install.clock += 1
    run()
    assertEquals(uploaded + 1, status().backedUpAt)
    // One photo that cannot go is no reason to say that backup does not work, one that could go is.
    phone.add("b.jpg")
    refuse("b.jpg")
    install.clock += 1
    backUp()
    assertEquals(uploaded + 2, status().backedUpAt)
    phone.add("clip.mp4")
    turn(true, NetworkRules(photosOnMobileData = true))
    conditions.network.value = NetworkKind.Metered
    install.clock += 1
    backUp()
    assertEquals(uploaded + 2, status().backedUpAt)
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
