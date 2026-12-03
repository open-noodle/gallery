package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.backup.Organized
import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * "Organize into albums" goes on when its page is left (slice 32). Asked again while it runs, it runs once more afterwards: albums were
 * chosen meanwhile. It belongs to a session and ends with it.
 */
class OrganizeRun(private val scope: CoroutineScope, sessions: Flow<Any?>, private val organize: suspend (relink: Boolean) -> Organized) {
  private val current = MutableStateFlow<Organizing>(Organizing.Idle)
  val state: StateFlow<Organizing> = current.asStateFlow()
  private var job: Job? = null

  /** The relink of the run that follows the one under way; null: none follows. */
  private var again: Boolean? = null

  init {
    scope.launch {
      sessions.distinctUntilChanged().drop(1).collect {
        job?.cancel()
        again = null
        current.value = Organizing.Idle
      }
    }
  }

  /** [relink]: the user chose albums or turned this on, so a server album that was deleted is made again. */
  fun start(relink: Boolean = false) {
    if (current.value == Organizing.Running) {
      again = again == true || relink
      return
    }
    current.value = Organizing.Running
    job = scope.launch {
      var next: Boolean? = relink
      var state: Organizing = Organizing.Idle
      while (next != null) {
        state = try {
          when (val outcome = organize(next)) {
            is Organized.Done -> Organizing.Done(outcome.added)
            Organized.Off -> Organizing.Idle
            is Organized.Failed -> Organizing.Failed(outcome.error.isAway)
          }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          Organizing.Failed(away = false)
        }
        next = again
        again = null
      }
      current.value = state
    }
  }

  private val AppError.isAway get() = this == AppError.Offline || this == AppError.Unreachable || this == AppError.LocalNetworkNotAllowed || this == AppError.UnverifiedNetwork
}
