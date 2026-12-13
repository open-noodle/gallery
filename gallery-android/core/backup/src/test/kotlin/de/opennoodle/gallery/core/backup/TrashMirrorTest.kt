package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.DeviceTrashMirroring
import de.opennoodle.gallery.core.api.MirrorConditions
import de.opennoodle.gallery.core.api.MirrorRun
import de.opennoodle.gallery.core.api.MirrorState
import de.opennoodle.gallery.core.api.MirroredTrash
import de.opennoodle.gallery.core.api.TrashMirrorFacts
import de.opennoodle.gallery.core.api.Untrashed
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Device trash mirroring's gating and order (`local_sync_service_test.dart > syncTrashedAssets`, `sync_stream.service.dart`). Given
 * the setting, the permission, whether a screen is shown and what the lists hold, when the mirror runs, then it brings back first and
 * moves second, remembers only what moved, and does nothing at all where a condition fails.
 */
class TrashMirrorTest {
  private val session = Session(AccountKey(RemoteId(1, 1), "here"), 1)

  private class Facts : TrashMirrorFacts {
    var trash: List<DeletedOnServer>? = emptyList()
    var restore: List<MirroredTrash>? = emptyList()
    val recorded = ArrayList<DeviceKey>()
    val forgotten = ArrayList<DeviceKey>()
    var asked = 0

    override suspend fun toTrash(session: Session) = trash.also { asked++ }
    override suspend fun toRestore(session: Session) = restore.also { asked++ }
    override suspend fun trashed(session: Session, photos: List<DeletedOnServer>) {
      recorded += photos.map { it.device }
    }

    override suspend fun forget(files: Collection<DeviceKey>) {
      forgotten += files
    }

    override val changes: Flow<Unit> = emptyFlow()
  }

  private class Phone : DeviceTrashMirroring {
    val calls = ArrayList<String>()
    var moves: (List<DeletedOnServer>) -> Set<DeviceKey> = { photos -> photos.mapTo(HashSet()) { it.device } }
    var back: (List<MirroredTrash>) -> Untrashed = { photos -> Untrashed(photos.mapTo(HashSet()) { it.device }) }

    override suspend fun trash(photos: List<DeletedOnServer>) = moves(photos).also { calls += "trash ${photos.size}" }
    override suspend fun restore(photos: List<MirroredTrash>) = back(photos).also { calls += "restore ${photos.size}" }
  }

  private class Conditions(
    override var isSupported: Boolean = true,
    var on: Boolean = true,
    var permitted: Boolean = true,
    var shown: Boolean = true,
  ) : MirrorConditions {
    override fun isOn() = on
    override fun mayManageMedia() = permitted
    override fun canAsk() = shown
  }

  private fun key(id: Long) = DeviceKey("external_primary", "v1", id)

  private fun offer(id: Long) = DeletedOnServer(key(id), RowKey(0, id), "$id.jpg", 0, byteArrayOf(id.toByte()), false, true)

  private fun moved(id: Long) = MirroredTrash(key(id), byteArrayOf(id.toByte()), false)

  private class Rig(val facts: Facts = Facts(), val phone: Phone = Phone(), val conditions: Conditions = Conditions(), signedIn: Boolean = true) {
    val mirror = TrashMirror({ if (signedIn) Session(AccountKey(RemoteId(1, 1), "here"), 1) else null }, facts, phone, conditions)
  }

  @Test
  fun `invokes the mirror when it is turned on and media management is allowed`() = runBlocking {
    val rig = Rig()
    rig.facts.trash = listOf(offer(1))
    assertEquals(MirrorRun(MirrorState.Done, trashed = 1), rig.mirror.run())
    assertEquals(listOf("trash 1"), rig.phone.calls)
  }

  @Test
  fun `skips it when media management is not allowed, and reads nothing`() = runBlocking {
    val rig = Rig(conditions = Conditions(permitted = false))
    rig.facts.trash = listOf(offer(1))
    assertEquals(MirrorRun(MirrorState.NoPermission), rig.mirror.run())
    assertEquals(0, rig.facts.asked)
    assertTrue(rig.phone.calls.isEmpty())
  }

  @Test
  fun `skips it when the setting is off, its default`() = runBlocking {
    val rig = Rig(conditions = Conditions(on = false))
    rig.facts.trash = listOf(offer(1))
    assertEquals(MirrorRun(MirrorState.Off), rig.mirror.run())
    assertEquals(0, rig.facts.asked)
  }

  @Test
  fun `skips it below Android 12`() = runBlocking {
    val rig = Rig(conditions = Conditions(isSupported = false))
    rig.facts.trash = listOf(offer(1))
    assertEquals(MirrorRun(MirrorState.Unsupported), rig.mirror.run())
    assertTrue(rig.phone.calls.isEmpty())
  }

  @Test
  fun `with work and no screen shown, it waits for the app to be open`() = runBlocking {
    val rig = Rig(conditions = Conditions(shown = false))
    rig.facts.restore = listOf(moved(2))
    assertEquals(MirrorRun(MirrorState.Waiting), rig.mirror.run())
    assertTrue(rig.phone.calls.isEmpty())
    rig.conditions.shown = true
    assertEquals(MirrorRun(MirrorState.Done, restored = 1), rig.mirror.run())
  }

  @Test
  fun `before a complete sync, or signed out, nothing moves`() = runBlocking {
    val rig = Rig()
    rig.facts.trash = null
    assertEquals(MirrorRun(MirrorState.Checking), rig.mirror.run())
    val out = Rig(signedIn = false)
    out.facts.trash = listOf(offer(1))
    assertEquals(MirrorRun(MirrorState.Checking), out.mirror.run())
    assertTrue(rig.phone.calls.isEmpty() && out.phone.calls.isEmpty())
  }

  @Test
  fun `does not attempt restore when there is nothing to restore`() = runBlocking {
    val rig = Rig()
    rig.facts.trash = listOf(offer(1))
    rig.mirror.run()
    assertEquals(listOf("trash 1"), rig.phone.calls)
    assertTrue(rig.facts.forgotten.isEmpty())
  }

  @Test
  fun `does not move files when there is nothing to trash`() = runBlocking {
    val rig = Rig()
    rig.facts.restore = listOf(moved(2))
    rig.mirror.run()
    assertEquals(listOf("restore 1"), rig.phone.calls)
    assertTrue(rig.facts.recorded.isEmpty())
  }

  @Test
  fun `brings back first, then moves, and forgets what came back or is gone from the phone's trash`() = runBlocking {
    val rig = Rig()
    rig.facts.trash = listOf(offer(1))
    rig.facts.restore = listOf(moved(2), moved(3))
    rig.phone.back = { Untrashed(setOf(key(2)), setOf(key(3))) }
    assertEquals(MirrorRun(MirrorState.Done, trashed = 1, restored = 1), rig.mirror.run())
    assertEquals(listOf("restore 2", "trash 1"), rig.phone.calls)
    assertEquals(setOf(key(2), key(3)), rig.facts.forgotten.toSet())
    assertEquals(listOf(key(1)), rig.facts.recorded)
  }

  @Test
  fun `records only the files that were moved to the phone's trash`() = runBlocking {
    val rig = Rig()
    rig.facts.trash = listOf(offer(1), offer(2), offer(3))
    rig.phone.moves = { setOf(key(2)) }
    assertEquals(MirrorRun(MirrorState.Done, trashed = 1), rig.mirror.run())
    assertEquals(listOf(key(2)), rig.facts.recorded)
  }
}
