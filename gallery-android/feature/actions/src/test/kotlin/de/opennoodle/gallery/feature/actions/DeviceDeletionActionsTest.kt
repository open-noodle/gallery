package de.opennoodle.gallery.feature.actions

import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Device deletion with the switch on: the three ways of Delete and Remove from this phone, each asked first, then by Android. */
class DeviceDeletionActionsTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val said = ArrayList<ActionMessage>()

  @After
  fun end() = scope.cancel()

  private fun stage(vararg photos: Photo, surface: Surface = Surface.Photos(), online: Boolean = true, on: Boolean = true) =
    Stage(scope, photos.toList(), surface, context(online = online, deviceDeletion = on)).also { stage -> scope.launch { stage.actions.messages.collect { said += it } } }

  private fun Stage.offered(action: AssetAction) = actions.offered.value.orEmpty().firstOrNull { it.first == action }?.second

  @Test
  fun `delete everywhere, the server's trash and the phone's, said first`() {
    val stage = stage(Photo(device = true), Photo())
    stage.actions.run(AssetAction.Delete)
    assertEquals(Question.Trash(count = 2, copiesStay = 0, copiesGo = 1), stage.actions.asked.value)
    stage.actions.answer(yes = true)
    val trash = stage.mutations.started.single() as Mutation.Trash
    assertEquals(1, trash.deviceCopies.size)
  }

  @Test
  fun `a selection whose own photos are all in the trash deletes for good, copies too`() {
    val stage = stage(Photo(trashed = true, device = true), Photo(trashed = true), surface = Surface.Trash)
    stage.actions.run(AssetAction.Delete)
    assertEquals(Question.DeleteForever(2, copiesStay = 0, copiesGo = 1), stage.actions.asked.value)
    stage.actions.answer(yes = true)
    assertEquals(1, (stage.mutations.started.single() as Mutation.DeleteForever).deviceCopies.size)
  }

  @Test
  fun `delete on device, photos only on this phone, or others', go from the phone alone`() {
    val stage = stage(Photo(remote = false, device = true), Photo(owner = OTHER, device = true), surface = Surface.DeviceAlbum)
    stage.actions.run(AssetAction.Delete)
    assertEquals(Question.DeleteFromDevice(2, ofOthers = true), stage.actions.asked.value)
    stage.actions.answer(yes = true)
    val gone = stage.mutations.started.single() as Mutation.DeleteDeviceFiles
    assertEquals(2, gone.copies.size)
    assertEquals(ActionMessage.DeviceDeleted(2, 0), said.single())
  }

  /** #1455: the server's copy is not the viewer's, so it is not said to stay. */
  @Test
  fun `delete on device says whose the server's copies are`() {
    val here = stage(Photo(remote = false, device = true))
    here.actions.run(AssetAction.Delete)
    assertEquals(Question.DeleteFromDevice(1, ofOthers = false), here.actions.asked.value)
    val others = stage(Photo(owner = OTHER, device = true))
    others.actions.run(AssetAction.Delete)
    assertEquals(Question.DeleteFromDevice(1, ofOthers = true), others.actions.asked.value)
  }

  @Test
  fun `remove from this phone takes copies of photos on the server, after asking`() {
    val stage = stage(Photo(device = true), Photo(device = true), Photo())
    assertTrue(stage.offered(AssetAction.RemoveDeviceCopy) is Eligibility.Enabled)
    stage.actions.run(AssetAction.RemoveDeviceCopy)
    assertEquals(Question.RemoveDeviceCopies(2), stage.actions.asked.value)
    stage.actions.answer(yes = true)
    assertEquals(2, (stage.mutations.started.single() as Mutation.RemoveDeviceCopies).copies.size)
  }

  // That the server's trash is then left alone is the mutation's own (MutationConformance): here the fake answers for it.
  @Test
  fun `declining Android's question says nothing and keeps the selection`() {
    val stage = stage(Photo(device = true))
    stage.mutations.declines = true
    stage.actions.run(AssetAction.Delete)
    stage.actions.answer(yes = true)
    assertEquals("the copy was in what Android was asked", 1, (stage.mutations.started.single() as Mutation.Trash).deviceCopies.size)
    assertEquals(emptyList<ActionMessage>(), said)
    assertEquals(1, stage.selection.state.value.size)
  }

  @Test
  fun `offline, what needs a live check is disabled`() {
    val stage = stage(Photo(device = true), online = false)
    assertEquals(Eligibility.Disabled(de.opennoodle.gallery.core.api.ActionVerb.RemoveDeviceCopy, DisabledReason.Offline), stage.offered(AssetAction.RemoveDeviceCopy))
  }

  @Test
  fun `switched off, the phone's copies stay and only the server's trash is asked for`() {
    val stage = stage(Photo(device = true), Photo(remote = false, device = true), on = false)
    assertNull(stage.offered(AssetAction.RemoveDeviceCopy))
    stage.actions.run(AssetAction.Delete)
    assertEquals(Question.Trash(count = 1, copiesStay = 1), stage.actions.asked.value)
    stage.actions.answer(yes = true)
    assertTrue((stage.mutations.started.single() as Mutation.Trash).deviceCopies.isEmpty())
  }

  @Test
  fun `deleting files of this phone is called Delete, because they go to the phone's trash`() {
    // Seen on a phone: the bar said "Delete permanently" of files Android keeps in its trash for 30 days.
    assertEquals(de.opennoodle.gallery.ui.design.strings.S.delete, faceOf(de.opennoodle.gallery.core.api.ActionVerb.DeleteFromDevice).label)
  }
}
