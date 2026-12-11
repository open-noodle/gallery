package de.opennoodle.gallery.feature.locked

import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Locking
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.eligibility
import de.opennoodle.gallery.core.api.offeredActions
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.locked.LockedFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Hands locked photos out, which the user asks for one by one. */
interface LockedTransfers {
  /** To another app. Null when it was asked, else why not. */
  suspend fun share(photos: List<AssetDetails>): AppError?

  /** Onto the phone, where every app sees them. How many failed. Goes on when the folder is closed. */
  fun download(photos: List<AssetDetails>): Deferred<Int>
}

sealed interface PhotosMessage {
  /** [undo] puts them back. */
  data class Unlocked(val count: Int, val undo: Mutation?) : PhotosMessage
  data class Deleted(val count: Int) : PhotosMessage
  data class Failed(val count: Int) : PhotosMessage
  data object ShareFailed : PhotosMessage
  data object Downloaded : PhotosMessage
  data object DownloadFailed : PhotosMessage
}

/** The open folder: its photos, and what is done with them. Closed, none of it is left. */
class LockedPhotos(
  parent: CoroutineScope,
  val source: TimelineSource,
  account: AccountKey?,
  context: Flow<ActionContext>,
  private val folder: LockedFolder,
  private val mutations: AssetMutationsPort,
  private val transfers: LockedTransfers,
) {
  private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
  val selection = Selection(scope, source, account)
  private val said = MutableSharedFlow<PhotosMessage>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val messages: Flow<PhotosMessage> = said
  private val working = MutableStateFlow(false)

  /** One thing at a time. */
  val busy: StateFlow<Boolean> = working.asStateFlow()

  private val known = context.stateIn(scope, SharingStarted.Eagerly, null)

  /** Null while nothing is selected, or it is not known yet what may be done. */
  val offered: StateFlow<List<Pair<AssetAction, Eligibility>>?> = combine(selection.state, known) { selected, context ->
    if (context == null || selected.isEmpty || !selected.isComplete) null else offeredActions(selected.facts, Surface.Locked, context)
  }.stateIn(scope, SharingStarted.Eagerly, null)

  fun close() {
    scope.cancel()
    source.close()
  }

  private fun enabled(action: AssetAction, selected: SelectionState): Eligibility.Enabled? =
    known.value?.let { eligibility(action, selected.facts, Surface.Locked, it) as? Eligibility.Enabled }?.takeIf { selected.isComplete }

  /** How many [delete] would be of. */
  val deletable: Int get() = enabled(AssetAction.Delete, selection.state.value)?.targets?.size ?: 0

  fun unlock() {
    val locking = enabled(AssetAction.Lock, selection.state.value)?.let { Locking.of(it) } ?: return
    change(locking.mutation) { count, undo -> PhotosMessage.Unlocked(count, undo) }
  }

  /** There is no trash for them. */
  fun delete() {
    val assets = enabled(AssetAction.Delete, selection.state.value)?.targets?.mapNotNull { it.ref.remote } ?: return
    change(Mutation.DeleteForever(assets)) { count, _ -> PhotosMessage.Deleted(count) }
  }

  fun undo(mutation: Mutation) {
    mutations.start(mutation)
  }

  private fun change(mutation: Mutation, message: (Int, Mutation?) -> PhotosMessage) = work {
    selection.leaves(mutation.assets)
    val change = mutations.start(mutation).also(folder::during)
    val result = change.await()
    selection.settled(result.done)
    if (result.done.isNotEmpty()) say(message(result.done.size, result.undo))
    val failed = mutation.assets.size - result.done.size
    // The server may have closed the folder.
    if (failed > 0) {
      say(PhotosMessage.Failed(failed))
      folder.check()
    }
  }

  fun share() = work {
    val photos = selected(AssetAction.Share)
    if (photos.isEmpty()) return@work
    if (transfers.share(photos) == null) selection.clear() else say(PhotosMessage.ShareFailed)
  }

  fun download() = work {
    val photos = selected(AssetAction.Download)
    if (photos.isEmpty()) return@work
    val download = transfers.download(photos).also(folder::during)
    selection.clear()
    say(if (download.await() == 0) PhotosMessage.Downloaded else PhotosMessage.DownloadFailed)
  }

  private suspend fun selected(action: AssetAction): List<AssetDetails> =
    enabled(action, selection.state.value)?.targets?.let { targets -> source.details(targets.map { it.ref.row }) }.orEmpty()

  private fun work(what: suspend () -> Unit) {
    if (!working.compareAndSet(expect = false, update = true)) return
    scope.launch {
      try {
        what()
      } finally {
        working.value = false
      }
    }
  }

  private fun say(message: PhotosMessage) {
    said.tryEmit(message)
  }
}
