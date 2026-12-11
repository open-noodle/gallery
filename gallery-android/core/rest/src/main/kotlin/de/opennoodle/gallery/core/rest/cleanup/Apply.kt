package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CancellationException

/** How far a commit has got, for the finish screen. */
data class ApplyProgress(val done: Int, val total: Int)

/** What a trash commit needs the user to confirm first (`cleanup-actions.ts`, `confirmCleanupTrash`). */
data class TrashCheck(val trashCount: Int, val inSpaces: Int, val external: Int, val trashEnabled: Boolean) {
  /** With the trash off a delete is permanent and is always confirmed; otherwise only for photos in a space or an external library. */
  val needsConfirmation: Boolean get() = trashCount > 0 && (!trashEnabled || inSpaces > 0 || external > 0)
}

enum class ApplyStatus {
  /** Everything marked was committed. */
  Applied,

  /** The user declined a confirmation: nothing was committed. */
  Cancelled,

  /** The shared-space lookup failed: nothing was committed. */
  LookupFailed,

  /** A commit failed part way: what came before is applied, the rest is still marked. */
  Failed,
}

data class ApplyResult(
  val status: ApplyStatus,
  /** What the server trashed: a subset of what was sent, the skipped ones are not in it. */
  val trashed: List<RemoteId> = emptyList(),
  val favorited: Int = 0,
  val kept: Int = 0,
  val skipped: List<Skipped> = emptyList(),
  /** Every id whose request went through, skipped ones included. */
  val applied: Set<RemoteId> = emptySet(),
  val stepsDone: Int = 0,
  val stepsTotal: Int = 0,
  val error: AppError? = null,
  /** The trash is on and something went there: the message may offer Undo. With the trash off nothing comes back. */
  val undoable: Boolean = false,
  /** The last request, the one that carried `completeMonthDay`, went through. */
  val dayCompleted: Boolean = false,
) {
  val isApplied: Boolean get() = status == ApplyStatus.Applied
}

/** Asked once a commit holds trash that needs confirming. True goes ahead. */
typealias Confirm = suspend (TrashCheck) -> Boolean

/**
 * What a cleanup asks of the rest of the app: taking photos back out of the trash and stacking a burst. The app does both through its
 * mutations (slice 16a), which keep the timeline in step; [changed] tells it that the server changed photos behind its back (a commit).
 */
interface CleanupActions {
  /** Null when it worked. */
  suspend fun restore(ids: List<RemoteId>): AppError?

  /** The first becomes the cover. Null when it worked. */
  suspend fun stack(ids: List<RemoteId>): AppError?

  fun changed() {}
}

internal fun errorOf(e: Throwable): AppError = when (e) {
  is CancellationException -> throw e
  is AppException -> e.error
  else -> AppError.Bug(e)
}

internal fun <T> List<T>.chunks(size: Int = CleanupServer.MAX_IDS): List<List<T>> = chunked(size)

/** Asks which of [trash] are in a shared space or an external library. Throws when the lookup fails. */
internal suspend fun CleanupServer.check(trash: List<RemoteId>, trashEnabled: Boolean): TrashCheck {
  val found = if (trash.isEmpty()) TrashLookup(emptySet(), emptySet()) else lookup(trash)
  return TrashCheck(trash.size, found.inSpaces.size, found.external.size, trashEnabled)
}

/** Null to go on; else what to answer instead. Nothing is ever trashed without the lookup. */
internal suspend fun CleanupServer.confirmTrash(trash: List<RemoteId>, trashEnabled: Boolean, confirm: Confirm?): ApplyResult? {
  if (trash.isEmpty()) return null
  val check = try {
    check(trash, trashEnabled)
  } catch (e: Exception) {
    return ApplyResult(ApplyStatus.LookupFailed, error = errorOf(e))
  }
  if (check.needsConfirmation && (confirm == null || !confirm(check))) return ApplyResult(ApplyStatus.Cancelled)
  return null
}
