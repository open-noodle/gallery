package de.opennoodle.gallery.feature.actions

import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.eligibility
import de.opennoodle.gallery.core.api.offeredActions
import de.opennoodle.gallery.core.api.shareQualities
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Photos to another app, onto this phone, onto the server. What the app does with the core's transfers. */
interface ActionTransfers {
  /**
   * Gets [photos] ready and hands them to another app. [onProgress] is between 0 and 1, null while that is not known. Cancelling the
   * caller cancels it and leaves nothing behind.
   */
  suspend fun share(photos: List<AssetDetails>, quality: ShareQuality, onProgress: (Float?) -> Unit): Shared

  /** Into `DCIM/Immich`, each file a task of its own with its notification. Goes on whatever becomes of the page. */
  fun download(photos: List<AssetDetails>): Deferred<Downloaded>

  /** Ahead of everything else, whatever the rules of backup say. How many were asked for. */
  suspend fun upload(files: List<DeviceKey>): Int
}

/** [count] were handed over; nothing at all when [count] is 0, for [error]. */
data class Shared(val count: Int, val failed: Int = 0, val error: AppError? = null)

data class Downloaded(val done: Int, val failed: Int = 0, val cancelled: Int = 0, val alreadyHere: Int = 0, val error: AppError? = null)

/** An action another slice brings: albums, spaces, tags, dates, places, the locked folder, links. It is offered only where one is given. */
fun interface ActionHandler {
  /** [eligible] says on which photos. The handler tells [selection] what leaves it and when it is through. */
  fun start(eligible: Eligibility.Enabled, selection: Selection)
}

/** What the bar can do by itself; the rest needs an [ActionHandler]. */
val ownActions: Set<AssetAction> = setOf(
  AssetAction.Share, AssetAction.Download, AssetAction.Delete, AssetAction.Favorite, AssetAction.Archive, AssetAction.Stack, AssetAction.Restore,
  AssetAction.Upload, AssetAction.RemoveDeviceCopy,
)

/** A question before an action. Each says what stays on this phone. */
sealed interface Question {
  val action: AssetAction

  /** Into the server's trash; [copiesStay] of them are on this phone too, and stay there, [copiesGo] go into its trash. */
  data class Trash(val count: Int, val copiesStay: Int, val copiesGo: Int = 0) : Question {
    override val action get() = AssetAction.Delete
  }

  /** For good, from the server. [copiesStay] stay on this phone, [copiesGo] go into its trash. */
  data class DeleteForever(val count: Int, val copiesStay: Int, val copiesGo: Int = 0) : Question {
    override val action get() = AssetAction.Delete
  }

  /** Files of this phone, into its trash, whatever the server has. [ofOthers]: what it has of them is someone else's. */
  data class DeleteFromDevice(val count: Int, val ofOthers: Boolean = false) : Question {
    override val action get() = AssetAction.Delete
  }

  /** Copies of this phone that the server has byte for byte, as it is asked again before. */
  data class RemoveDeviceCopies(val count: Int) : Question {
    override val action get() = AssetAction.RemoveDeviceCopy
  }

  /** Which copy to share, asked by a long press. */
  data class Quality(val choices: List<ShareQuality>) : Question {
    override val action get() = AssetAction.Share
  }
}

/** What is said afterwards. Counts are of photos. */
sealed interface ActionMessage {
  /**
   * [undo] takes it back, where it can be. [copiesStay]: of photos that went from the server, on this phone. [failed] of the others are as
   * they were, for [reason].
   */
  data class Changed(
    val verb: ActionVerb, val count: Int, val undo: Mutation? = null, val copiesStay: Int = 0, val failed: Int = 0, val reason: AppError? = null,
  ) : ActionMessage

  /** [count] of the photos are as they were, for [reason]. Null [verb]: an undo. */
  data class NotChanged(val verb: ActionVerb?, val count: Int, val reason: AppError?) : ActionMessage

  /** Nothing was asked: the server cannot be reached. Nothing is kept for later: offline edits could conflict. */
  data object Offline : ActionMessage

  /** Of files of this phone alone: [deleted] went, [kept] stayed (not the server's byte for byte, changed, or the user said no). */
  data class DeviceDeleted(val deleted: Int, val kept: Int) : ActionMessage

  data class ShareFailed(val count: Int, val reason: AppError?) : ActionMessage

  data class Downloading(val count: Int, val alreadyHere: Int) : ActionMessage

  data class Downloaded(val result: de.opennoodle.gallery.feature.actions.Downloaded) : ActionMessage

  data class Uploading(val count: Int) : ActionMessage
}

/** While photos are got ready for another app. [fraction] is null while unknown. */
data class Preparing(val fraction: Float?)

/** Where an action comes from. */
class ActionPorts(
  val mutations: AssetMutationsPort,
  val transfers: ActionTransfers,
  /** Of the page's photos. */
  val details: suspend (List<RowKey>) -> List<AssetDetails>,
  /** What a plain tap on Share sends. */
  val shareQuality: () -> ShareQuality = { ShareQuality.Original },
)

/**
 * The actions of a selection on [surface]: what is offered (the action matrix through `eligibility`), the question before it, the work and what
 * is said afterwards. One per page with a selection; the work outlives it where the core's does.
 */
class SelectionActions(
  private val scope: CoroutineScope,
  val selection: Selection,
  private val surface: Surface,
  context: Flow<ActionContext>,
  private val ports: ActionPorts,
  private val handlers: Map<AssetAction, ActionHandler> = emptyMap(),
) {
  private val known: StateFlow<ActionContext?> = context.stateIn(scope, SharingStarted.Eagerly, null)

  /** Null while nothing is selected, or what is selected is not read yet. Disabled ones too, with why. */
  val offered: StateFlow<List<Pair<AssetAction, Eligibility>>?> = combine(selection.state, known) { selected, context ->
    offer(selected, context)
  }.stateIn(scope, SharingStarted.Eagerly, null)

  private val questions = MutableStateFlow<Question?>(null)
  val asked: StateFlow<Question?> = questions.asStateFlow()

  private val preparing = MutableStateFlow<Preparing?>(null)
  val sharing: StateFlow<Preparing?> = preparing.asStateFlow()
  private var shareJob: Job? = null

  private val working = MutableStateFlow(false)

  /** A change is on its way to the server. The bar waits for it. */
  val busy: StateFlow<Boolean> = working.asStateFlow()

  private val said = MutableSharedFlow<ActionMessage>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val messages: Flow<ActionMessage> = said

  /** The bar's tap. Asks first where that is called for. */
  fun run(action: AssetAction) {
    if (working.value) return
    val eligible = when (val found = now(action)) {
      is Eligibility.Enabled -> found
      is Eligibility.Disabled -> return if (found.reason == DisabledReason.Offline) say(ActionMessage.Offline) else Unit
      Eligibility.Hidden, null -> return
    }
    handlers[action]?.let { return it.start(eligible, selection) }
    when (eligible.verb) {
      ActionVerb.Share -> share(eligible, ports.shareQuality())
      ActionVerb.Download -> download(eligible)
      ActionVerb.Upload -> upload(eligible)
      // Unfavorite takes photos off the Favorites page.
      ActionVerb.Favorite -> change(Mutation.SetFavorite(eligible.remote(), true), leaves = false)
      ActionVerb.Unfavorite -> change(Mutation.SetFavorite(eligible.remote(), false), leaves = surface == Surface.Favorites)
      ActionVerb.Archive -> change(Mutation.Archive(eligible.remote()))
      ActionVerb.Unarchive -> change(Mutation.Unarchive(eligible.remote()))
      ActionVerb.Restore -> change(Mutation.Restore(eligible.remote()))
      ActionVerb.Stack -> change(Mutation.Stack(eligible.remote()), leaves = false)
      ActionVerb.Unstack -> change(Mutation.Unstack(eligible.remote(), eligible.targets.mapNotNullTo(LinkedHashSet()) { it.stack }), leaves = false)
      ActionVerb.Trash -> {
        val copies = eligible.copies()
        // The trash can be undone; what becomes of the phone's copies is said first.
        when {
          copies == 0 -> change(Mutation.Trash(eligible.remote()))
          deletesCopies() -> questions.value = Question.Trash(eligible.targets.size, 0, copies)
          else -> questions.value = Question.Trash(eligible.targets.size, copies)
        }
      }
      ActionVerb.DeleteForever -> questions.value =
        if (deletesCopies()) Question.DeleteForever(eligible.targets.size, 0, eligible.copies()) else Question.DeleteForever(eligible.targets.size, eligible.copies())
      ActionVerb.DeleteFromDevice -> questions.value = Question.DeleteFromDevice(eligible.targets.size, eligible.targets.any { it.isServerPhoto })
      ActionVerb.RemoveDeviceCopy -> questions.value = Question.RemoveDeviceCopies(eligible.targets.size)
      else -> Unit
    }
  }

  /** The long press: Share asks which copy, where there is a choice. Elsewhere it is a tap. */
  fun runChoosing(action: AssetAction) {
    val eligible = now(action) as? Eligibility.Enabled
    if (action != AssetAction.Share || eligible == null || action in handlers) return run(action)
    val choices = shareQualities(eligible.targets)
    if (choices.size < 2) return run(action)
    questions.value = Question.Quality(choices)
  }

  /** [quality] answers [Question.Quality]; it is chosen this once and changes no setting. */
  fun answer(yes: Boolean, quality: ShareQuality? = null) {
    val question = questions.value ?: return
    questions.value = null
    if (!yes) return
    // What is selected may have changed under the question: it is asked of what is selected now.
    val eligible = now(question.action) as? Eligibility.Enabled ?: return
    when (question) {
      // The phone's copies go only where the switch lets them; the system asks once more.
      is Question.Trash -> if (eligible.verb == ActionVerb.Trash) {
        if (deletesCopies()) change(Mutation.Trash(eligible.remote(), eligible.deviceCopies())) else change(Mutation.Trash(eligible.remote()), copiesStay = eligible.copies())
      }
      is Question.DeleteForever -> if (eligible.verb == ActionVerb.DeleteForever) {
        if (deletesCopies()) change(Mutation.DeleteForever(eligible.remote(), eligible.deviceCopies())) else change(Mutation.DeleteForever(eligible.remote()), copiesStay = eligible.copies())
      }
      is Question.DeleteFromDevice -> if (eligible.verb == ActionVerb.DeleteFromDevice) change(Mutation.DeleteDeviceFiles(eligible.targets.mapNotNull { it.ref.device }))
      is Question.RemoveDeviceCopies -> if (eligible.verb == ActionVerb.RemoveDeviceCopy) change(Mutation.RemoveDeviceCopies(eligible.deviceCopies()), leaves = false)
      is Question.Quality -> share(eligible, quality ?: ports.shareQuality())
    }
  }

  /** Takes back what a message offered to. */
  fun undo(mutation: Mutation) {
    scope.launch {
      val result = try {
        ports.mutations.start(mutation).await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        return@launch say(ActionMessage.NotChanged(null, maxOf(mutation.assets.size, 1), AppError.Bug(e)))
      }
      val failed = mutation.assets.size - result.done.size
      if (!result.isSuccess || failed > 0) say(ActionMessage.NotChanged(null, maxOf(failed, 1), result.error))
    }
  }

  fun cancelShare() {
    shareJob?.cancel()
  }

  private fun offer(selected: SelectionState, context: ActionContext?): List<Pair<AssetAction, Eligibility>>? {
    if (context == null || selected.isEmpty || !selected.isComplete) return null
    return offeredActions(selected.facts, surface, context).filter { (action, _) -> action in ownActions || action in handlers }
  }

  private fun now(action: AssetAction): Eligibility? {
    val selected = selection.state.value
    val context = known.value ?: return null
    if (selected.isEmpty || !selected.isComplete || (action !in ownActions && action !in handlers)) return null
    return eligibility(action, selected.facts, surface, context)
  }

  /** Whether the phone's copies go with what goes from the server (`DeviceDeletionSwitch`). */
  private fun deletesCopies() = known.value?.deviceDeletion == true

  private fun change(mutation: Mutation, leaves: Boolean = true, copiesStay: Int = 0) {
    if (!working.compareAndSet(expect = false, update = true)) return
    if (leaves) selection.leaves(mutation.assets)
    val change = ports.mutations.start(mutation)
    scope.launch {
      try {
        val result = change.await()
        told(mutation, result, copiesStay)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        selection.settled(emptyList())
        say(ActionMessage.NotChanged(mutation.verb, mutation.assets.size, AppError.Bug(e)))
      } finally {
        working.value = false
      }
    }
  }

  private fun told(mutation: Mutation, result: MutationResult, copiesStay: Int) {
    val verb = mutation.verb ?: return
    // The user said no to the system's question: nothing happened, and that is no news.
    if (result.declined) return selection.settled(emptyList())
    if (mutation.assets.isEmpty() && mutation.copies.isNotEmpty()) {
      if (result.deviceKept == 0 && result.error == null) selection.clear() else selection.settled(emptyList())
      return say(ActionMessage.DeviceDeleted(result.deviceDeleted, result.deviceKept))
    }
    // What failed stays selected, so that it can be tried again.
    if (result.failed.isEmpty() && result.error == null) selection.clear() else selection.settled(result.done)
    val failed = mutation.assets.size - result.done.size
    // One message, so that its undo is there however many failed.
    if (result.done.isNotEmpty()) say(ActionMessage.Changed(verb, result.done.size, result.undo, copiesStay.coerceAtMost(result.done.size), failed, result.error.takeIf { failed > 0 }))
    else say(ActionMessage.NotChanged(verb, maxOf(failed, 1), result.error))
  }

  private fun share(eligible: Eligibility.Enabled, quality: ShareQuality) {
    if (shareJob?.isActive == true) return
    preparing.value = Preparing(null)
    shareJob = scope.launch {
      try {
        val photos = ports.details(eligible.targets.map { it.ref.row })
        val shared = ports.transfers.share(photos, quality) { preparing.value = Preparing(it) }
        if (shared.count > 0) selection.clear()
        if (shared.count == 0 || shared.failed > 0) say(ActionMessage.ShareFailed(if (shared.count == 0) photos.size else shared.failed, shared.error))
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        say(ActionMessage.ShareFailed(eligible.targets.size, AppError.Bug(e)))
      } finally {
        preparing.value = null
      }
    }
  }

  /** The bar waits while the photos are read, so that a second tap fetches nothing twice. */
  private fun download(eligible: Eligibility.Enabled) {
    if (!working.compareAndSet(expect = false, update = true)) return
    scope.launch {
      val download = try {
        val photos = ports.details(eligible.targets.map { it.ref.row })
        val started = ports.transfers.download(photos)
        selection.clear()
        val missing = photos.count { it.ref.device == null }
        say(ActionMessage.Downloading(missing, photos.size - missing))
        started.takeIf { missing > 0 }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        say(ActionMessage.Downloaded(Downloaded(0, failed = eligible.targets.size, error = AppError.Bug(e))))
        null
      } finally {
        working.value = false
      }
      try {
        download?.let { say(ActionMessage.Downloaded(it.await())) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        say(ActionMessage.Downloaded(Downloaded(0, failed = eligible.targets.size, error = AppError.Bug(e))))
      }
    }
  }

  private fun upload(eligible: Eligibility.Enabled) {
    val files = eligible.targets.mapNotNull { it.ref.device }
    scope.launch {
      val asked = try {
        ports.transfers.upload(files)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        return@launch say(ActionMessage.NotChanged(ActionVerb.Upload, files.size, AppError.Bug(e)))
      }
      selection.clear()
      say(ActionMessage.Uploading(asked))
    }
  }

  private fun say(message: ActionMessage) {
    said.tryEmit(message)
  }
}

private fun Eligibility.Enabled.remote(): List<RemoteId> = targets.mapNotNull { it.ref.remote }

/** Photos on the server that are also on this phone. */
private fun Eligibility.Enabled.copies(): Int = targets.count(AssetFacts::isOnBoth)

private fun Eligibility.Enabled.deviceCopies(): List<DeviceKey> = targets.filter(AssetFacts::isOnBoth).mapNotNull { it.ref.device }

private val AssetFacts.isOnBoth: Boolean get() = ref.remote != null && ref.device != null
