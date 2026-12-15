package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.backup.BackupStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest

/**
 * The moment between two uploads (iOS `BetweenUploads.swift`). The engine's list of what is on its way empties when one upload
 * ends and fills again when the next begins, often a second later; shown as it is, the page lost its "On their way" item and its
 * sentence in that moment and got them back, and everything below moved each time (issue 1419). While more can go now, the last
 * uploads stay on the page for [HOLD] milliseconds; the next upload, or the end of the hold, replaces them.
 */
internal class BetweenUploads {
  private var shown: BackupStatus? = null
  private var emptySince: Long? = null

  /** The status to show for [status] at [now], and when to ask again (epoch milliseconds) if it holds. */
  fun show(status: BackupStatus?, now: Long): Pair<BackupStatus?, Long?> {
    if (status == null || status.uploading.isNotEmpty()) {
      shown = status?.takeIf { it.uploading.isNotEmpty() }
      emptySince = null
      return status to null
    }
    val last = shown
    if (last == null || !moreCanGo(status)) return clear(status)
    val since = emptySince ?: now
    emptySince = since
    if (now - since >= HOLD) return clear(status)
    return status.copy(uploading = last.uploading) to since + HOLD
  }

  private fun clear(status: BackupStatus): Pair<BackupStatus?, Long?> {
    shown = null
    emptySince = null
    return status to null
  }

  /** Nothing stands in the way and something is left to send or to read. */
  private fun moreCanGo(status: BackupStatus): Boolean {
    val totals = status.totals ?: return false
    return status.reason == null && totals.waiting - totals.failingCount > 0
  }

  companion object {
    const val HOLD = 3_000L
  }
}

/** The statuses as the backup page shows them: the last uploads stay for a moment between two (`BetweenUploads`). */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<BackupStatus?>.steadyBetweenUploads(clock: () -> Long): Flow<BackupStatus?> {
  val between = BetweenUploads()
  return transformLatest { status ->
    val now = clock()
    val (shown, askAgainAt) = between.show(status, now)
    emit(shown)
    if (askAgainAt != null) {
      delay(askAgainAt - now)
      emit(between.show(status, askAgainAt).first)
    }
  }
}
