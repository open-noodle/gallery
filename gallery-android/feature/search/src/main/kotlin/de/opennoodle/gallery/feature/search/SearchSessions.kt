package de.opennoodle.gallery.feature.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The signed-in session's page search, kept while the session lasts (iOS keeps its `SearchSessionModel` in `Features` the same
 * way): a window made again, after a turn or a change of theme or language, finds it as it was, its answer still on its page, so
 * that the viewer over that page finds its photo again (#1474). The navigation ends it as before ([SearchSession.follow] with null),
 * and so does the session ending or changing. What only a window has, the navigation that keeps what is asked, comes from the
 * window drawn now ([rememberSessionSearch]).
 *
 * Main thread: [work] runs there, as the window's own scope did.
 */
class SearchSessions(
  private val work: CoroutineScope,
  sessions: StateFlow<SessionState>,
  /** A search for the session, on a scope of its own, that saves what it asks through `save`. */
  private val make: (session: Session, work: CoroutineScope, save: (String) -> Unit) -> SearchSession,
) {
  private class Held(val session: Session, val search: SearchSession, val job: Job)

  private var held: Held? = null

  /** The navigation of the window drawn now, which keeps what a search asks; null between windows, when nothing is asked. */
  var navigate: (((Navigation) -> Navigation) -> Unit)? = null

  init {
    work.launch {
      sessions.collect { state ->
        val now = (state as? SessionState.Active)?.session
        held?.takeIf { it.session != now }?.let(::end)
      }
    }
  }

  /** The search of [session]: the same one while the session lasts. */
  fun of(session: Session): SearchSession {
    held?.takeIf { it.session == session }?.let { return it.search }
    held?.let(::end)
    val job = SupervisorJob(work.coroutineContext[Job])
    return Held(session, make(session, CoroutineScope(work.coroutineContext + job), ::save), job).also { held = it }.search
  }

  private fun save(state: String) {
    navigate?.invoke { now -> now.searched { it.copy(state = state) } }
  }

  /** Its page gets its own photos back, and nothing of it goes on. */
  private fun end(was: Held) {
    if (held === was) held = null
    was.search.follow(null)
    was.job.cancel()
  }
}

/**
 * [session]'s search, kept by [searches] beyond this window: the window only lends it [navigate] while it is drawn. Going away it
 * ends nothing; the navigation of the next window says whether the search is still open.
 */
@Composable
fun rememberSessionSearch(searches: SearchSessions, session: Session, navigate: ((Navigation) -> Navigation) -> Unit): SearchSession {
  val search = remember(searches, session) { searches.of(session) }
  DisposableEffect(searches, navigate) {
    searches.navigate = navigate
    onDispose { if (searches.navigate == navigate) searches.navigate = null }
  }
  return search
}
