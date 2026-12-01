package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement

/**
 * What the signed-in server says about itself, read whenever it starts to answer. Until then it is what it said last, from
 * [cache]. Nothing of one account's outlives it.
 */
class LiveServerFacts(
  scope: CoroutineScope,
  private val sessions: SessionPort,
  link: Flow<ServerLink?>,
  private val transport: (Session) -> HttpTransport,
  private val cache: ServerCache? = null,
) {
  private val current = MutableStateFlow(ServerFacts())
  val state: StateFlow<ServerFacts> = current.asStateFlow()

  /** Whose [current] is. */
  private var of: AccountKey? = null

  /** One at a time changes [of] and [current], and what is kept. */
  private val turn = Mutex()

  init {
    scope.launch {
      combine(sessions.state, link.map { it != null && it.state == ServerState.Reachable && it.isAvailable }.distinctUntilChanged()) { state, reachable ->
        (state as? SessionState.Active)?.session to reachable
      }.distinctUntilChanged().collectLatest { (session, reachable) ->
        turn.withLock { follow(session?.account) }
        if (session != null && reachable) read(session)
      }
    }
  }

  /** After a config event, or because the user asked. */
  suspend fun refresh() {
    (sessions.state.value as? SessionState.Active)?.let { read(it.session) }
  }

  /** As the server sent it. What is no version is nothing. */
  fun released(version: JsonElement) {
    val latest = try {
      ApiCaller.json.decodeFromJsonElement(ServerVersion.serializer(), version)
    } catch (_: SerializationException) {
      return
    }
    current.update { it.copy(latest = latest) }
  }

  /** With what it said last, before anything is added to it: a server that says nothing takes nothing of it away. */
  private suspend fun follow(account: AccountKey?) {
    if (account == of) return
    current.value = account?.let { remembered(it) } ?: ServerFacts()
    of = account
  }

  private suspend fun read(session: Session) {
    sessions.run(session, { ServerFacts.load(transport(session)) }) { read ->
      turn.withLock {
        // It may have ended while another had its turn.
        if ((sessions.state.value as? SessionState.Active)?.session != session) return@withLock
        follow(session.account)
        try {
          // Kept before it is shown: what was seen once is known after a restart.
          cache?.write(session.account, FACTS, ApiCaller.json.encodeToString(current.value.updatedBy(read)))
        } finally {
          current.update { it.updatedBy(read) }
        }
      }
    }
  }

  private suspend fun remembered(account: AccountKey): ServerFacts? = try {
    cache?.read(account, FACTS)?.let { ApiCaller.json.decodeFromString<ServerFacts>(it) }
  } catch (_: SerializationException) {
    null
  }

  private companion object {
    const val FACTS = "facts"
  }
}
