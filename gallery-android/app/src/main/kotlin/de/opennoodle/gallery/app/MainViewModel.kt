package de.opennoodle.gallery.app

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.model.DeepLink
import de.opennoodle.gallery.core.model.DeepLinkParser
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.viewer.KeptClip
import de.opennoodle.gallery.feature.viewer.KeptPicture
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** [pending] waits for a session. */
data class MainState(val session: SessionState, val pending: Route?, val navigation: Navigation)

/** Why a link, or what another app handed over, opened nothing. */
enum class LinkNotice {
  /** No page of this app is what it names. */
  Unsupported,

  /** Somebody else has the phone. */
  ReadOnly,

  /** A photo that is not here, or not to be seen from a link. */
  NotHere,
}

/**
 * Where the user is, across rotation and process death. [canOpen]: a slice has registered a page for it. [readOnly]: nothing from
 * outside opens. [onNotice] hears of every link that opened nothing.
 */
class MainViewModel(
  private val saved: SavedStateHandle,
  private val session: Deferred<SessionPort>,
  private val canOpen: (Route) -> Boolean,
  private val readOnly: () -> Boolean = { false },
  private val onNotice: (LinkNotice) -> Unit,
) : ViewModel() {
  private val pending = saved.getStateFlow<String?>(PENDING, null)
  private val navigation = saved.getStateFlow<String?>(NAVIGATION, null)

  /** Whose [navigation] it is: none from before it was kept, "" signed out. */
  private val navigationOf = saved.getStateFlow<String?>(NAVIGATION_OF, null)
  private val shownNotice = MutableStateFlow<LinkNotice?>(null)

  /** Said once, until [noticed]. Not kept over a process death: it was about the moment. */
  val notice: StateFlow<LinkNotice?> = shownNotice.asStateFlow()

  /** Null until the stored session is read. */
  val state: StateFlow<MainState?> = flow {
    emitAll(
      combine(session.await().state, pending, navigation, navigationOf) { session, pending, navigation, of ->
        val waiting = pending?.let(::route)
        // The next account's screens come before the old pages are cleared below: they are not shown to it in between.
        val shown = if (of == null || of == ownerOf(session)) navigation(navigation) else Navigation()
        MainState(session, waiting.takeIf { session !is SessionState.Active }, shown)
      },
    )
  }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

  /** The viewer's video while the window is made again (a turn): it goes on in the next one. */
  val keptClip = KeptClip(viewModelScope)

  /** The viewer's photo likewise: the next window shows it from its first frame. */
  val keptPicture = KeptPicture()

  init {
    // After the process ended, a search comes back only where it was open.
    navigation.value?.let { text -> saved[NAVIGATION] = Json.encodeToString(navigation(text).restored(Policy(readOnly = readOnly()))) }
    viewModelScope.launch {
      var before: SessionState? = null
      session.await().state.collect {
        val was = before
        before = it
        // Where someone was, or wanted to go, is not where the next one is taken.
        if (was is SessionState.Active && (it as? SessionState.Active)?.session?.account != was.session.account) {
          saved[PENDING] = null
          saved[NAVIGATION] = null
          keptClip.release()
          keptPicture.release()
        }
        if (it is SessionState.Active) follow()
      }
    }
  }

  override fun onCleared() {
    keptClip.release()
    keptPicture.release()
  }

  fun open(link: String) {
    viewModelScope.launch {
      val signedIn = session.await().state.value is SessionState.Active
      when (val parsed = DeepLinkParser.parse(link, signedIn)) {
        is DeepLink.NeedsSession -> saved[PENDING] = Json.encodeToString<Route>(parsed.route)
        is DeepLink.Open -> go(parsed.route)
        DeepLink.Unsupported -> tell(LinkNotice.Unsupported)
        DeepLink.Home -> Unit
      }
    }
  }

  fun tell(notice: LinkNotice) {
    onNotice(notice)
    shownNotice.value = notice
  }

  fun noticed() {
    shownNotice.value = null
  }

  /** From a notification of the app's own. */
  fun open(route: Route) {
    viewModelScope.launch {
      if (session.await().state.value is SessionState.Active) go(route) else saved[PENDING] = Json.encodeToString(route)
    }
  }

  /**
   * What follows each change of the navigation: the search taking itself along to a page pushed over it, or back with a page left.
   * The signed-in session's search sets it; [before] and [after] are the navigation around one change.
   */
  var follows: (before: Navigation, after: Navigation) -> Navigation = { _, after -> after }

  fun navigate(change: (Navigation) -> Navigation) {
    val owner = state.value?.session?.let(::ownerOf).orEmpty()
    // Nor built on.
    val before = if (navigationOf.value == null || navigationOf.value == owner) navigation(navigation.value) else Navigation()
    saved[NAVIGATION] = Json.encodeToString(follows(before, change(before)))
    saved[NAVIGATION_OF] = owner
  }

  private fun ownerOf(state: SessionState): String = (state as? SessionState.Active)?.session?.account?.let { "${it.userId}/${it.local}" }.orEmpty()

  /** Signed in: what waited is opened now. */
  private fun follow() {
    val route = pending.value?.let(::route) ?: return
    saved[PENDING] = null
    go(route)
  }

  private fun go(route: Route) = when {
    readOnly() -> tell(LinkNotice.ReadOnly)
    canOpen(route) -> navigate { it.push(route) }
    else -> tell(LinkNotice.Unsupported)
  }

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
    const val NAVIGATION_OF = "navigation of"
  }
}
