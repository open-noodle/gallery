package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What the signed-in server says about itself, read whenever it starts to answer. Nothing of one account's outlives it. */
class LiveServerFacts(
  scope: CoroutineScope,
  private val sessions: SessionPort,
  link: Flow<ServerLink?>,
  private val transport: (Session) -> HttpTransport,
) {
  private val current = MutableStateFlow(ServerFacts())
  val state: StateFlow<ServerFacts> = current.asStateFlow()
  private var of: Session? = null

  init {
    scope.launch {
      combine(sessions.state, link.map { it != null && it.state == ServerState.Reachable && it.isAvailable }.distinctUntilChanged()) { state, reachable ->
        (state as? SessionState.Active)?.session to reachable
      }.distinctUntilChanged().collectLatest { (session, reachable) ->
        if (session?.account != of?.account) current.value = ServerFacts()
        of = session
        if (session != null && reachable) read(session)
      }
    }
  }

  /** After a config event, or because the user asked. */
  suspend fun refresh() {
    (sessions.state.value as? SessionState.Active)?.let { read(it.session) }
  }

  private suspend fun read(session: Session) {
    sessions.run(session, { ServerFacts.load(transport(session)) }) { current.value = current.value.updatedBy(it) }
  }
}
