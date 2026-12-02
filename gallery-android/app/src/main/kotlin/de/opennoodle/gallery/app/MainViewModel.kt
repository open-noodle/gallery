package de.opennoodle.gallery.app

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.model.DeepLink
import de.opennoodle.gallery.core.model.DeepLinkParser
import de.opennoodle.gallery.core.model.Navigation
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
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** [pending] waits for a session. */
data class MainState(val session: SessionState, val pending: Route?, val navigation: Navigation)

/** Where the user is, across rotation and process death. [canOpen]: a slice has registered a page for it. */
class MainViewModel(
  private val saved: SavedStateHandle,
  private val session: Deferred<SessionPort>,
  private val canOpen: (Route) -> Boolean,
  private val onUnsupportedLink: () -> Unit,
) : ViewModel() {
  private val pending = saved.getStateFlow<String?>(PENDING, null)
  private val navigation = saved.getStateFlow<String?>(NAVIGATION, null)

  /** Null until the stored session is read. */
  val state: StateFlow<MainState?> = flow {
    emitAll(
      combine(session.await().state, pending, navigation) { session, pending, navigation ->
        val waiting = pending?.let(::route)
        MainState(session, waiting.takeIf { session !is SessionState.Active }, navigation(navigation))
      },
    )
  }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

  init {
    viewModelScope.launch {
      var before: SessionState? = null
      session.await().state.collect {
        val was = before
        before = it
        // Where someone was, or wanted to go, is not where the next one is taken.
        if (was is SessionState.Active && (it as? SessionState.Active)?.session?.account != was.session.account) {
          saved[PENDING] = null
          saved[NAVIGATION] = null
        }
        if (it is SessionState.Active) follow()
      }
    }
  }

  fun open(link: String) {
    viewModelScope.launch {
      val signedIn = session.await().state.value is SessionState.Active
      when (val parsed = DeepLinkParser.parse(link, signedIn)) {
        is DeepLink.NeedsSession -> saved[PENDING] = Json.encodeToString<Route>(parsed.route)
        is DeepLink.Open -> go(parsed.route)
        DeepLink.Unsupported -> onUnsupportedLink()
      }
    }
  }

  /** From a notification of the app's own. */
  fun open(route: Route) {
    viewModelScope.launch {
      if (session.await().state.value is SessionState.Active) go(route) else saved[PENDING] = Json.encodeToString(route)
    }
  }

  fun navigate(change: (Navigation) -> Navigation) {
    saved[NAVIGATION] = Json.encodeToString(change(navigation(navigation.value)))
  }

  /** Signed in: what waited is opened now. */
  private fun follow() {
    val route = pending.value?.let(::route) ?: return
    saved[PENDING] = null
    go(route)
  }

  private fun go(route: Route) = if (canOpen(route)) navigate { it.push(route) } else onUnsupportedLink()

  /** What an older version of the app saved may mean nothing here. */
  private fun navigation(text: String?): Navigation = text?.let { decode<Navigation>(it) } ?: Navigation()

  private fun route(text: String): Route? = decode(text)

  private inline fun <reified T> decode(text: String): T? = try {
    Json.decodeFromString<T>(text)
  } catch (_: SerializationException) {
    null
  }

  private companion object {
    const val PENDING = "pending"
    const val NAVIGATION = "navigation"
  }
}
