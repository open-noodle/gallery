package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.device.DeletedOnServerAllowance
import de.opennoodle.gallery.core.device.DeletedOnServerCopies
import de.opennoodle.gallery.core.device.DeletedOnServerRemover
import de.opennoodle.gallery.core.device.DeviceFileTypes
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.model.DeviceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Photos deleted on the server, still on this phone (owner, 2026-12-06), across the real seams: the server deletes, sync records it,
 * the backup status counts it and holds it back, and the deletion goes through the system's question, here a fake media store.
 */
class DeletedOnServerFlowTest : BackupTest() {
  /** The media store's deletion, with the system's question. */
  private class Store(private val app: App) : DeletedOnServerRemover {
    val asked = ArrayList<List<DeviceKey>>()
    var declines = false

    override suspend fun remove(allowance: DeletedOnServerAllowance): Set<DeviceKey> {
      asked += allowance.photos
      if (declines) return emptySet()
      for (key in allowance.photos) app.phone.delete(app.phone.volume(key.volume).files.single { app.key(it) == key })
      return allowance.photos.toSet()
    }
  }

  private fun App.removal(store: Store) = DeletedOnServerCopies(DeviceFileTypes { facts.find(it)?.type }, phone, store)

  private suspend fun App.offered() = engine.deletedOnServer().associate { offer -> phone.volume(offer.device.volume).files.single { key(it) == offer.device }.name to offer.isInTrash }

  /** a.jpg deleted for good on the server, b.jpg in its trash, c.jpg still there. */
  private suspend fun App.deletedOnTheWeb(): Map<String, Phone.File> {
    val files = listOf("a", "b", "c").associateWith { phone.add("$it.jpg", content = it) }
    setUp(me)
    assertDone(3, backUp())
    syncs()
    val assets = cloud.of(me).associateBy { it.name.removeSuffix(".jpg") }
    cloud.delete(assets.getValue("a"))
    cloud.change(assets.getValue("b")) { trashed = true }
    syncs()
    return files
  }

  @Test
  fun `deleted for good and in the trash are both offered, counted on the card, and not uploaded again`() = app {
    deletedOnTheWeb()
    assertEquals(mapOf("a.jpg" to false, "b.jpg" to true), offered())
    val totals = totals()
    assertEquals(2 to 1, totals.deletedOnServer to totals.heldForAnswer)
    assertEquals(0, totals.waiting)
    assertEquals(emptyMap<BackupGroup, List<String>>(), lists() - BackupGroup.InServerTrash)
    assertDone(0, run())
    assertEquals(3, uploads().size)
  }

  @Test
  fun `delete from device reads each again and goes through the system's question, once for all`() = app {
    deletedOnTheWeb()
    val store = Store(this)
    val done = removal(store).remove(engine.deletedOnServer())
    assertEquals(1, store.asked.size)
    assertEquals(2, done.deleted.size)
    assertEquals(listOf("c.jpg"), phone.volume(Phone.PRIMARY).files.map { it.name })
    index()
    assertEquals(emptyMap<String, Boolean>(), offered())
    assertTrue(cloud.events.none { it is Cloud.Event.Deleted })
  }

  @Test
  fun `a photo edited since the server had its bytes stays, and is said to`() = app {
    val files = deletedOnTheWeb()
    val offered = engine.deletedOnServer()
    phone.edit(files.getValue("a"), "a, edited")
    val store = Store(this)
    val done = removal(store).remove(offered)
    assertEquals(listOf(key(files.getValue("b"))), store.asked.single())
    assertEquals(mapOf(key(files.getValue("a")) to CopyRefusal.Differs), done.kept)
  }

  @Test
  fun `declining the system's question changes nothing, here or on the server`() = app {
    deletedOnTheWeb()
    val store = Store(this).apply { declines = true }
    val requests = cloud.requests.size
    val done = removal(store).remove(engine.deletedOnServer())
    assertTrue(done.declined)
    assertEquals(3, phone.volume(Phone.PRIMARY).files.size)
    assertEquals(mapOf("a.jpg" to false, "b.jpg" to true), offered())
    assertEquals(requests, cloud.requests.size)
  }

  @Test
  fun `keep on device keeps them off the server for good, and trying again uploads the one deleted for good`() = app {
    val files = deletedOnTheWeb()
    engine.keepOnDevice(engine.deletedOnServer().map { it.device })
    assertEquals(emptyMap<String, Boolean>(), offered())
    assertEquals(1 to 0, totals().run { keptOff to leftOut })
    assertDone(0, run())
    install.clock += 30L * 86_400_000
    assertDone(0, run())
    engine.retry(listOf(key(files.getValue("a"))))
    assertDone(1, run())
    assertEquals(4, uploads().size)
    syncs()
    // The server has a.jpg again; b.jpg is still kept.
    assertEquals(emptyMap<String, Boolean>(), offered())
  }

  /** The owner's phone, 2026-12-06: kept, then deleted for good, it was "Left out by you" as a photo this phone could not read. */
  @Test
  fun `one kept on the device is kept off the server once deleted for good, says no failure, and uploads once when wanted again`() = app {
    deletedOnTheWeb()
    engine.keepOnDevice(engine.deletedOnServer().map { it.device })
    // b.jpg is still in the server's trash: it stays there, and is offered no more.
    assertEquals(mapOf(BackupGroup.KeptOff to listOf("a.jpg"), BackupGroup.InServerTrash to listOf("b.jpg")), lists())
    cloud.delete(cloud.of(me).single { it.name == "b.jpg" })
    syncs()
    assertEquals(mapOf(BackupGroup.KeptOff to listOf("a.jpg", "b.jpg")), lists().mapValues { it.value.sorted() })
    assertEquals(listOf(null, null), all(BackupGroup.KeptOff).map { it.reason })
    assertEquals(2 to 0, totals().run { keptOff to leftOut })
    assertEquals(emptyMap<String, Boolean>(), offered())
    assertDone(0, run())
    val b = all(BackupGroup.KeptOff).single { it.item.name == "b.jpg" }.item.device
    engine.retry(listOf(b))
    assertDone(1, run())
    assertDone(0, run())
    assertEquals(4, uploads().size)
    assertEquals("b.jpg", uploads().last().name)
    syncs()
    assertEquals(mapOf(BackupGroup.KeptOff to listOf("a.jpg")), lists())
  }

  @Test
  fun `a photo the server deleted that this phone never had is not offered`() = app {
    phone.add("mine.jpg", content = "mine")
    setUp(me)
    assertDone(1, backUp())
    cloud.delete(cloud.store(me, "elsewhere".encodeToByteArray(), "elsewhere.jpg"))
    syncs()
    assertEquals(emptyMap<String, Boolean>(), offered())
  }
}
