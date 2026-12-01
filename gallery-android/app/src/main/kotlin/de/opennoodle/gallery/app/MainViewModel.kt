package de.opennoodle.gallery.app

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.model.DeepLink
import de.opennoodle.gallery.core.model.DeepLinkParser
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** [pending] waits for a session; [route] is where the app is. */
data class MainState(val session: SessionState, val pending: Route?, val route: Route)

class MainViewModel(
  private val saved: SavedStateHandle,
  private val session: Deferred<SessionPort>,
  private val onUnsupportedLink: () -> Unit,
) : ViewModel() {
  private val pending = saved.getStateFlow<String?>(PENDING, null)

  /** Null until the stored session is read. */
  val state: StateFlow<MainState?> = flow {
    emitAll(
      session.await().state.combine(pending) { session, pending ->
        val waiting = pending?.let { Json.decodeFromString<Route>(it) }
        MainState(session, waiting.takeIf { session !is SessionState.Active }, Route.Connect)
      },
    )
  }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

  fun open(link: String) {
    viewModelScope.launch {
      val signedIn = session.await().state.value is SessionState.Active
      when (val parsed = DeepLinkParser.parse(link, signedIn)) {
        is DeepLink.NeedsSession -> saved[PENDING] = Json.encodeToString<Route>(parsed.route)
        // Destinations arrive with their slices.
        is DeepLink.Open -> Unit
        DeepLink.Unsupported -> onUnsupportedLink()
      }
    }
  }

  private companion object {
    const val PENDING = "pending"
  }
}
