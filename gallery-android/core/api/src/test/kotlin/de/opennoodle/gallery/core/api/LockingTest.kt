package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `lock_action_test.dart`, with the phone's copies as they are treated with device deletion off and on. */
class LockingTest {
  private val me = RemoteId(9, 9)
  private val file = DeviceKey("external_primary", "v", 7)
  private var rows = 0L
  private fun photo(owner: RemoteId? = me, locked: Boolean = false, device: DeviceKey? = null): AssetFacts {
    val row = ++rows
    return AssetFacts(AssetRef(RowKey(0, row), RemoteId(1, row), device), owner, visibility = if (locked) AssetVisibility.Locked else AssetVisibility.Timeline)
  }

  private fun locking(vararg photos: AssetFacts, on: Surface = Surface.Photos(), deviceDeletion: Boolean = false): Locking? =
    (eligibility(AssetAction.Lock, photos.toList(), on, ActionContext(me, deviceDeletion = deviceDeletion)) as? Eligibility.Enabled)?.let { Locking.of(it, deviceDeletion) }

  private val AssetFacts.id get() = ref.remote!!

  @Test
  fun `locks the viewer's own, and those not locked yet`() {
    val mine = photo()
    val theirs = photo(owner = RemoteId(8, 8))
    val locked = photo(locked = true)
    assertEquals(Mutation.Lock(listOf(mine.id)), locking(mine, theirs, locked)!!.mutation)
    assertNull("nothing to lock", locking(theirs))
  }

  @Test
  fun `what is all locked is unlocked`() {
    val locked = photo(locked = true)
    val unlocking = locking(locked, on = Surface.Locked)!!
    assertEquals(Mutation.Unlock(listOf(locked.id)), unlocking.mutation)
    assertNull("nothing is asked", unlocking.question)
  }

  @Test
  fun `without a copy on the phone nothing is asked`() = assertNull(locking(photo())!!.question)

  @Test
  fun `with one it is said that it stays, and it does`() {
    val merged = photo(device = file)
    val alone = photo()
    val locking = locking(merged, alone)!!
    assertEquals(LockQuestion.DeviceCopiesStay, locking.question)
    assertEquals(Mutation.Lock(listOf(merged.id, alone.id), listOf(file)), locking.mutation)
  }

  @Test
  fun `once files may be deleted it is said that they go`() =
    assertEquals(LockQuestion.DeviceCopiesGo, locking(photo(device = file), deviceDeletion = true)!!.question)

  @Test
  fun `unlocking leaves the phone's copy alone`() {
    val locked = photo(locked = true, device = file)
    val unlocking = locking(locked, on = Surface.Locked, deviceDeletion = true)!!
    assertEquals(Mutation.Unlock(listOf(locked.id)) to null, unlocking.mutation to unlocking.question)
  }

  @Test
  fun `another action is no locking`() =
    assertNull(Locking.of(Eligibility.Enabled(ActionVerb.Archive, listOf(photo()))))
}
