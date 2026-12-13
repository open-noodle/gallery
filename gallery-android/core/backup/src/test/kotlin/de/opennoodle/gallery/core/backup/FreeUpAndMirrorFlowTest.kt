package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.FreeUpOutcome
import de.opennoodle.gallery.core.api.FreeUpRemoval
import de.opennoodle.gallery.core.api.FreeUpRules
import de.opennoodle.gallery.core.api.MirrorConditions
import de.opennoodle.gallery.core.api.MirrorRun
import de.opennoodle.gallery.core.api.MirrorState
import de.opennoodle.gallery.core.api.Untrashed
import de.opennoodle.gallery.core.db.DatabaseFreeUp
import de.opennoodle.gallery.core.db.DatabaseTrashMirror
import de.opennoodle.gallery.core.device.CheckedDeletion
import de.opennoodle.gallery.core.device.DeviceFileTypes
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.device.PhotoRemover
import de.opennoodle.gallery.core.device.PhotoRestorer
import de.opennoodle.gallery.core.device.TrashMirrorCopies
import de.opennoodle.gallery.core.model.DeviceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Free up space and device trash mirroring across the real seams: the device index and sync give the candidates, the live check and Android's question (here a fake
 * media store with a trash) decide what goes; the server's trash moves copies to the phone's trash and its restore brings them back.
 */
class FreeUpAndMirrorFlowTest : BackupTest() {
  /** The media store's trash: what goes there is no longer seen by the index, and can come back. */
  private class Store(private val app: App) : PhotoRemover, PhotoRestorer {
    val asked = ArrayList<List<DeviceKey>>()
    var declines = false

    private fun file(key: DeviceKey) = app.phone.volume(key.volume).files.singleOrNull { app.key(it) == key }

    override suspend fun remove(files: List<DeviceKey>, trash: Boolean): Set<DeviceKey> {
      asked += files
      if (declines) return emptySet()
      return files.filter { key -> file(key)?.takeIf { !it.trashed }?.also { app.phone.trash(it) } != null }.toSet()
    }

    override suspend fun restore(files: List<DeviceKey>): Untrashed {
      asked += files
      val (back, gone) = files.partition { key -> file(key)?.takeIf { it.trashed }?.also { app.phone.trash(it, false) } != null }
      return Untrashed(back.toSet(), gone.toSet())
    }
  }

  private class Open(var shown: Boolean = true) : MirrorConditions {
    override val isSupported = true
    override fun isOn() = true
    override fun mayManageMedia() = true
    override fun canAsk() = shown
  }

  private fun App.types() = DeviceFileTypes { facts.find(it)?.type }

  private fun App.onPhone() = phone.volume(Phone.PRIMARY).files.filter { !it.trashed }.map { it.name }.sorted()

  private fun App.mirror(store: Store, open: Open = Open()) =
    TrashMirror({ session }, DatabaseTrashMirror(db), TrashMirrorCopies(types(), phone, store, store), open)

  @Test
  fun `free up space offers what the server has, reads each again, asks Android in parts and frees what went`() = app {
    phone.add("a.jpg", content = "a")
    phone.add("b.jpg", content = "bb")
    phone.add("c.jpg", content = "ccc")
    setUp(me)
    assertDone(3, backUp())
    syncs()
    phone.add("new.jpg", content = "not uploaded yet")
    index()
    val scan = DatabaseFreeUp(db) { session }.scan(FreeUpRules(before = Long.MAX_VALUE))!!
    assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), scan.photos.map { it.name }.sorted())
    assertEquals(1, scan.notOnServer)
    // Edited after the scan: its bytes are no longer the server's, so it stays.
    phone.edit(phone.volume(Phone.PRIMARY).files.single { it.name == "b.jpg" }, "b, edited")
    val store = Store(this)
    val outcome = FreeUpRemoval.remove(scan.photos, CheckedDeletion(types(), phone, engine.copyCheck, store), batch = 1)
    assertEquals(FreeUpOutcome(deleted = 2, bytes = 4, kept = 1), outcome)
    assertEquals("one question per part that still had something to go", 2, store.asked.size)
    assertEquals(listOf("b.jpg", "new.jpg"), onPhone())
    assertTrue(cloud.events.none { it is Cloud.Event.Deleted })
    index()
    assertEquals(emptyList<String>(), DatabaseFreeUp(db) { session }.scan(FreeUpRules(before = Long.MAX_VALUE))!!.photos.map { it.name })
  }

  @Test
  fun `declining Android's question frees nothing`() = app {
    phone.add("a.jpg", content = "a")
    setUp(me)
    assertDone(1, backUp())
    syncs()
    val scan = DatabaseFreeUp(db) { session }.scan(FreeUpRules(before = Long.MAX_VALUE))!!
    val store = Store(this).apply { declines = true }
    val outcome = FreeUpRemoval.remove(scan.photos, CheckedDeletion(types(), phone, engine.copyCheck, store))
    assertEquals(FreeUpOutcome(kept = 1, declined = true), outcome)
    assertEquals(listOf("a.jpg"), onPhone())
  }

  @Test
  fun `the server's trash moves the copy to the phone's trash, and its restore brings it back`() = app {
    phone.add("a.jpg", content = "a")
    phone.add("b.jpg", content = "b")
    setUp(me)
    assertDone(2, backUp())
    syncs()
    val a = cloud.of(me).single { it.name == "a.jpg" }
    cloud.change(a) { trashed = true }
    syncs()
    val store = Store(this)
    val open = Open(shown = false)
    val mirror = mirror(store, open)
    assertEquals("not while the app is closed", MirrorRun(MirrorState.Waiting), mirror.run())
    open.shown = true
    assertEquals(MirrorRun(MirrorState.Done, trashed = 1), mirror.run())
    assertEquals(listOf("b.jpg"), onPhone())
    index()
    assertEquals("moved once", MirrorRun(MirrorState.Done), mirror.run())
    cloud.change(a) { trashed = false }
    syncs()
    assertEquals(MirrorRun(MirrorState.Done, restored = 1), mirror.run())
    assertEquals(listOf("a.jpg", "b.jpg"), onPhone())
    index()
    assertEquals(MirrorRun(MirrorState.Done), mirror.run())
    assertEquals(listOf(1, 1), store.asked.map { it.size })
    // The server was asked to change nothing.
    assertTrue(cloud.events.none { it is Cloud.Event.Deleted })
  }
}
