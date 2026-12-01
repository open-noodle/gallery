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

/** [pending] waits for a session; [pages] lie above the first screen, which the session decides. */
data class MainState(val session: SessionState, val pending: Route?, val pages: List<Route>)

class MainViewModel(
  private val saved: SavedStateHandle,
  private val session: Deferred<SessionPort>,
  private val onUnsupportedLink: () -> Unit,
) : ViewModel() {
  private val pending = saved.getStateFlow<String?>(PENDING, null)
  private val pages = saved.getStateFlow(PAGES, "[]")

  /** Null until the stored session is read. */
  val state: StateFlow<MainState?> = flow {
    emitAll(
      combine(session.await().state, pending, pages) { session, pending, pages ->
        val waiting = pending?.let { Json.decodeFromString<Route>(it) }
        MainState(session, waiting.takeIf { session !is SessionState.Active }, Json.decodeFromString(pages))
      },
    )
  }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

  init {
    viewModelScope.launch {
      var before: SessionState? = null
      session.await().state.collect {
        // Where someone wanted to go is not where the next one is taken.
        if (before is SessionState.Active && it !is SessionState.Active) saved[PENDING] = null
        before = it
      }
    }
  }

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

  fun push(page: Route) = change { if (it.lastOrNull() == page) it else it + page }

  fun pop() = change { it.dropLast(1) }

  private fun change(to: (List<Route>) -> List<Route>) {
    saved[PAGES] = Json.encodeToString(to(Json.decodeFromString<List<Route>>(pages.value)))
  }

  private companion object {
    const val PENDING = "pending"
    const val PAGES = "pages"
  }
}
