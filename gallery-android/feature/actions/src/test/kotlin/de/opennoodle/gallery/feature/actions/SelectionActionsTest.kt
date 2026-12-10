package de.opennoodle.gallery.feature.actions

import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the bar does with a selection, from the Flutter app's actions and appendix B, with the device copies left alone (spec 7). */
class SelectionActionsTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val said = ArrayList<ActionMessage>()

  @After
  fun end() = scope.cancel()

  private fun stage(vararg photos: Photo, surface: Surface = Surface.Photos(), context: de.opennoodle.gallery.core.api.ActionContext = context(), quality: ShareQuality = ShareQuality.Original, handlers: Map<AssetAction, ActionHandler> = emptyMap()) =
    Stage(scope, photos.toList(), surface, context, handlers, quality).also { stage -> scope.launch { stage.actions.messages.collect { said += it } } }

  private fun ids(vararg i: Int) = i.map(::remoteOf)

  private fun Stage.offered(action: AssetAction) = actions.offered.value.orEmpty().firstOrNull { it.first == action }?.second

  // Favorite

  @Test
  fun `favorite is of anyone's photos that are not yet, by the viewer's own list`() {
    val stage = stage(Photo(favorite = true), Photo(owner = OTHER), Photo(), Photo(remote = false, device = true))
    stage.actions.run(AssetAction.Favorite)
    assertEquals(listOf(Mutation.SetFavorite(ids(1, 2), true)), stage.mutations.started)
    assertEquals(listOf(ActionMessage.Changed(ActionVerb.Favorite, 2)), said)
    assertTrue("done, the bar goes", stage.selection.state.value.isEmpty)
  }

  @Test
  fun `a server without favorites of its own favorites the viewer's photos only`() {
    val stage = stage(Photo(owner = OTHER), Photo(), context = context(capabilities = Capability.entries.toSet() - Capability.ViewerFavorites))
    stage.actions.run(AssetAction.Favorite)
    assertEquals(listOf(Mutation.SetFavorite(ids(1), true)), stage.mutations.started)
  }

  @Test
  fun `when all are favorites it takes them off, and it cannot be undone`() {
    val stage = stage(Photo(favorite = true), Photo(owner = OTHER, favorite = true))
    assertEquals(ActionVerb.Unfavorite, (stage.offered(AssetAction.Favorite) as Eligibility.Enabled).verb)
    stage.actions.run(AssetAction.Favorite)
    assertEquals(listOf(Mutation.SetFavorite(ids(0, 1), false)), stage.mutations.started)
    assertNull((said.single() as ActionMessage.Changed).undo)
  }

  // Archive

  @Test
  fun `archive moves the viewer's own photos on the timeline, and can be undone`() {
    val stage = stage(Photo(), Photo(owner = OTHER), Photo(visibility = AssetVisibility.Archive), Photo())
    stage.actions.run(AssetAction.Archive)
    assertEquals(listOf(Mutation.Archive(ids(0, 3))), stage.mutations.started)
    val told = said.single() as ActionMessage.Changed
    assertEquals(ActionVerb.Archive, told.verb)
    assertEquals(Mutation.Unarchive(ids(0, 3)), told.undo)
    assertEquals("they left as asked: nobody is told that they vanished", 0, stage.selection.state.value.vanished)

    stage.actions.undo(told.undo!!)
    assertEquals(Mutation.Unarchive(ids(0, 3)), stage.mutations.started.last())
    assertEquals(1, said.size)
  }

  @Test
  fun `in the archive it takes photos out`() {
    val stage = stage(Photo(visibility = AssetVisibility.Archive), Photo(visibility = AssetVisibility.Archive), surface = Surface.Archive)
    stage.actions.run(AssetAction.Archive)
    assertEquals(listOf(Mutation.Unarchive(ids(0, 1))), stage.mutations.started)
  }

  @Test
  fun `an undo that fails says so`() {
    val stage = stage(Photo())
    stage.actions.run(AssetAction.Archive)
    stage.mutations.fails = mapOf(remoteOf(0) to AppError.Unreachable)
    stage.actions.undo((said.single() as ActionMessage.Changed).undo!!)
    assertEquals(ActionMessage.NotChanged(null, 1, AppError.Unreachable), said.last())
  }

  // Trash and delete

  @Test
  fun `the trash asks nothing when no copy is on this phone, and can be undone`() {
    val stage = stage(Photo(), Photo(owner = OTHER), Photo(remote = false, device = true))
    stage.actions.run(AssetAction.Delete)
    assertNull(stage.actions.asked.value)
    assertEquals(listOf(Mutation.Trash(ids(0))), stage.mutations.started)
    assertEquals(ActionMessage.Changed(ActionVerb.Trash, 1, Mutation.Restore(ids(0))), said.single())
  }

  @Test
  fun `a photo also on this phone goes to the server's trash only, after saying that the copy here stays`() {
    val stage = stage(Photo(device = true), Photo(device = true), Photo())
    stage.actions.run(AssetAction.Delete)
    assertEquals(Question.Trash(count = 3, copiesStay = 2), stage.actions.asked.value)
    assertTrue("nothing before the answer", stage.mutations.started.isEmpty())

    stage.actions.answer(yes = true)
    val trash = stage.mutations.started.single() as Mutation.Trash
    assertEquals(ids(0, 1, 2), trash.assets)
    assertTrue("no device file is deleted", trash.deviceCopies.isEmpty())
    assertEquals(ActionMessage.Changed(ActionVerb.Trash, 3, Mutation.Restore(ids(0, 1, 2)), copiesStay = 2), said.single())
  }

  @Test
  fun `declining does nothing`() {
    val stage = stage(Photo(device = true))
    stage.actions.run(AssetAction.Delete)
    stage.actions.answer(yes = false)
    assertNull(stage.actions.asked.value)
    assertTrue(stage.mutations.started.isEmpty())
    assertEquals(1, stage.selection.state.value.size)
  }

  @Test
  fun `in the trash it deletes for good, after asking, and never the copies on this phone`() {
    val stage = stage(Photo(trashed = true, device = true), Photo(trashed = true), surface = Surface.Trash)
    stage.actions.run(AssetAction.Delete)
    assertEquals(Question.DeleteForever(2, copiesStay = 1), stage.actions.asked.value)
    stage.actions.answer(yes = true)
    val gone = stage.mutations.started.single() as Mutation.DeleteForever
    assertEquals(ids(0, 1), gone.assets)
    assertTrue(gone.deviceCopies.isEmpty())
    assertEquals("not to be undone", ActionMessage.Changed(ActionVerb.DeleteForever, 2, null, 1), said.single())
  }

  @Test
  fun `a server without a trash deletes for good, after asking`() {
    val stage = stage(Photo(), context = context(capabilities = Capability.entries.toSet() - Capability.Trash))
    stage.actions.run(AssetAction.Delete)
    assertEquals(Question.DeleteForever(1, 0), stage.actions.asked.value)
  }

  @Test
  fun `restoring from the trash can be undone`() {
    val stage = stage(Photo(trashed = true), Photo(trashed = true), surface = Surface.Trash)
    stage.actions.run(AssetAction.Restore)
    assertEquals(listOf(Mutation.Restore(ids(0, 1))), stage.mutations.started)
    assertEquals(Mutation.Trash(ids(0, 1)), (said.single() as ActionMessage.Changed).undo)
    assertEquals(0, stage.selection.state.value.vanished)
  }

  // Stack

  @Test
  fun `stacking takes two of the viewer's own photos, and unstacking those in stacks`() {
    val one = stage(Photo())
    assertNull("one photo is no stack", one.offered(AssetAction.Stack))
    val two = stage(Photo(), Photo(owner = OTHER), Photo())
    two.actions.run(AssetAction.Stack)
    assertEquals(listOf(Mutation.Stack(ids(0, 2))), two.mutations.started)
    assertEquals(ActionMessage.Changed(ActionVerb.Stack, 2), said.last())

    val stacked = stage(Photo(stack = RemoteId(3, 1)), Photo(stack = RemoteId(3, 2)))
    stacked.actions.run(AssetAction.Stack)
    assertEquals(listOf(Mutation.Unstack(ids(0, 1), setOf(RemoteId(3, 1), RemoteId(3, 2)))), stacked.mutations.started)
  }

  // What failed

  @Test
  fun `what the server refused is said with its reason, and stays selected`() {
    val stage = stage(Photo(), Photo(), Photo(), Photo())
    stage.mutations.fails = mapOf(remoteOf(1) to AppError.Forbidden, remoteOf(3) to AppError.Forbidden)
    stage.actions.run(AssetAction.Archive)
    assertEquals(
      listOf(ActionMessage.Changed(ActionVerb.Archive, 2, Mutation.Unarchive(ids(0, 2)), failed = 2, reason = AppError.Forbidden)), said,
    )
    assertEquals(2, stage.selection.state.value.size)
    assertEquals(setOf(remoteOf(1), remoteOf(3)), stage.selection.state.value.facts.map { it.ref.remote }.toSet())
    assertEquals(0, stage.selection.state.value.vanished)
  }

  @Test
  fun `when the server refused all, nothing is said to be done`() {
    val stage = stage(Photo(), Photo())
    stage.mutations.fails = mapOf(remoteOf(0) to AppError.Unreachable, remoteOf(1) to AppError.Unreachable)
    stage.actions.run(AssetAction.Favorite)
    assertEquals(listOf(ActionMessage.NotChanged(ActionVerb.Favorite, 2, AppError.Unreachable)), said)
    assertEquals(2, stage.selection.state.value.size)
  }

  @Test
  fun `one thing at a time`() {
    val stage = stage(Photo(), Photo())
    stage.mutations.waits = CompletableDeferred()
    stage.actions.run(AssetAction.Favorite)
    assertTrue(stage.actions.busy.value)
    stage.actions.run(AssetAction.Archive)
    assertEquals(1, stage.mutations.started.size)
    stage.mutations.waits!!.complete(Unit)
    assertFalse(stage.actions.busy.value)
  }

  // Without the server

  @Test
  fun `without the server what needs it is disabled, and a tap asks nothing of it`() {
    val stage = stage(Photo(device = true), Photo(), context = context(online = false))
    val favorite = stage.offered(AssetAction.Favorite) as Eligibility.Disabled
    assertEquals(DisabledReason.Offline, favorite.reason)
    stage.actions.run(AssetAction.Favorite)
    stage.actions.run(AssetAction.Delete)
    assertTrue("nothing is kept for later", stage.mutations.started.isEmpty())
    assertEquals(listOf(ActionMessage.Offline, ActionMessage.Offline), said)
  }

  @Test
  fun `without the server the phone's own photos are shared`() {
    val stage = stage(Photo(remote = false, device = true), Photo(device = true), context = context(online = false))
    assertTrue(stage.offered(AssetAction.Share) is Eligibility.Enabled)
    stage.actions.run(AssetAction.Share)
    assertEquals(1, stage.transfers.shared.size)
  }

  @Test
  fun `read-only offers nothing`() {
    val stage = stage(Photo(), context = context(readOnly = true))
    assertEquals(emptyList<Any>(), stage.actions.offered.value)
  }

  // Share

  @Test
  fun `a tap shares in the quality of the settings`() {
    val stage = stage(Photo(), Photo(remote = false, device = true), quality = ShareQuality.Preview)
    stage.actions.run(AssetAction.Share)
    assertEquals(listOf(listOf(remoteOf(0), null) to ShareQuality.Preview), stage.transfers.shared)
    assertTrue("handed over, the bar goes", stage.selection.state.value.isEmpty)
    assertNull(stage.actions.sharing.value)
    assertTrue(said.isEmpty())
  }

  @Test
  fun `a long press asks which copy, this once`() {
    val stage = stage(Photo(), Photo(kind = AssetKind.Video))
    stage.actions.runChoosing(AssetAction.Share)
    assertEquals(Question.Quality(listOf(ShareQuality.Original, ShareQuality.Preview)), stage.actions.asked.value)
    assertTrue(stage.transfers.shared.isEmpty())
    stage.actions.answer(yes = true, ShareQuality.Preview)
    assertEquals(ShareQuality.Preview, stage.transfers.shared.single().second)

    stage.selectAll()
    stage.actions.run(AssetAction.Share)
    assertEquals("the setting is as it was", ShareQuality.Original, stage.transfers.shared.last().second)
  }

  @Test
  fun `videos alone have no smaller copy, and a long press shares them`() {
    val stage = stage(Photo(kind = AssetKind.Video))
    stage.actions.runChoosing(AssetAction.Share)
    assertNull(stage.actions.asked.value)
    assertEquals(1, stage.transfers.shared.size)
  }

  @Test
  fun `preparing can be cancelled, and that is no failure`() {
    val stage = stage(Photo())
    stage.transfers.shareHangs = true
    stage.actions.run(AssetAction.Share)
    assertEquals(Preparing(0.5f), stage.actions.sharing.value)
    stage.actions.cancelShare()
    assertNull(stage.actions.sharing.value)
    assertTrue(said.isEmpty())
    assertEquals("still selected", 1, stage.selection.state.value.size)
  }

  @Test
  fun `a share that could not be got ready says why`() {
    val stage = stage(Photo(), Photo())
    stage.transfers.shareAnswer = Shared(0, 2, AppError.Unreachable)
    stage.actions.run(AssetAction.Share)
    assertEquals(listOf(ActionMessage.ShareFailed(2, AppError.Unreachable)), said)
    assertEquals(2, stage.selection.state.value.size)
  }

  // Download and upload

  @Test
  fun `download fetches what is not on this phone yet, and says how it went`() {
    val stage = stage(Photo(), Photo(device = true), Photo(owner = OTHER), Photo(remote = false, device = true))
    stage.actions.run(AssetAction.Download)
    assertEquals(listOf(listOf(remoteOf(0), remoteOf(2))), stage.transfers.downloaded)
    assertEquals(listOf(ActionMessage.Downloading(2, alreadyHere = 1)), said)
    assertTrue(stage.selection.state.value.isEmpty)
    stage.transfers.downloadAnswer.complete(Downloaded(1, failed = 1, error = AppError.DeviceFull))
    assertEquals(ActionMessage.Downloaded(Downloaded(1, failed = 1, error = AppError.DeviceFull)), said.last())
  }

  @Test
  fun `upload asks for the phone's own photos, ahead of backup`() {
    val stage = stage(Photo(remote = false, device = true), Photo(device = true), Photo())
    stage.actions.run(AssetAction.Upload)
    assertEquals(listOf(listOf(deviceOf(0))), stage.transfers.uploaded)
    assertEquals(listOf(ActionMessage.Uploading(1)), said)
  }

  @Test
  fun `a download whose photos cannot be read says so, and a second tap meanwhile fetches nothing twice`() {
    val stage = stage(Photo(), Photo())
    stage.page.detailsWait = CompletableDeferred()
    stage.actions.run(AssetAction.Download)
    stage.actions.run(AssetAction.Download)
    stage.page.detailsWait?.complete(Unit)
    assertEquals(1, stage.transfers.downloaded.size)

    val broken = stage(Photo(), Photo())
    broken.page.detailsFail = IllegalStateException("the database")
    broken.actions.run(AssetAction.Download)
    val told = said.last() as ActionMessage.Downloaded
    assertEquals(2, told.result.failed)
    assertTrue(told.result.error is AppError.Bug)
    assertTrue("nothing went, the selection stays", !broken.selection.state.value.isEmpty)
  }

  @Test
  fun `an upload that cannot be asked for says so`() {
    val stage = stage(Photo(remote = false, device = true))
    stage.transfers.uploadFails = IllegalStateException("the journal")
    stage.actions.run(AssetAction.Upload)
    val told = said.single() as ActionMessage.NotChanged
    assertEquals(ActionVerb.Upload, told.verb)
    assertTrue(told.reason is AppError.Bug)
  }

  @Test
  fun `an undo whose port breaks says so`() {
    val stage = stage(Photo())
    stage.actions.run(AssetAction.Archive)
    stage.mutations.breaks = IllegalStateException("a bug")
    stage.actions.undo((said.single() as ActionMessage.Changed).undo!!)
    val told = said.last() as ActionMessage.NotChanged
    assertNull(told.verb)
    assertTrue(told.reason is AppError.Bug)
  }

  // What other slices bring

  @Test
  fun `an action of another slice is offered where it is handed in, and does what it says`() {
    assertNull(stage(Photo()).offered(AssetAction.Lock))
    var got: Eligibility.Enabled? = null
    val stage = stage(Photo(), Photo(owner = OTHER), handlers = mapOf(AssetAction.Lock to ActionHandler { eligible, _ -> got = eligible }))
    stage.actions.run(AssetAction.Lock)
    assertEquals(ActionVerb.Lock, got!!.verb)
    assertEquals(ids(0), got.targets.map { it.ref.remote })
    assertTrue(stage.mutations.started.isEmpty())
  }

  @Test
  fun `nothing is offered before what is selected is known`() {
    val stage = Stage(scope, listOf(Photo()), select = false)
    assertNull(stage.actions.offered.value)
    stage.selectAll()
    assertTrue(stage.actions.offered.value!!.isNotEmpty())
  }
}
