package de.opennoodle.gallery.app

import androidx.lifecycle.SavedStateHandle
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
  private val session = object : SessionPort {
    override val state = MutableStateFlow<SessionState>(SessionState.SignedOut)
    override suspend fun signIn(account: AccountKey, secret: SessionSecret): Session = throw UnsupportedOperationException()
    override suspend fun signOut() = Unit
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = Unit
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit) = Outcome.Dropped
  }
  private val active = SessionState.Active(Session(AccountKey(RemoteId(0, 1), "a"), 1))
  private val saved = SavedStateHandle()

  @Before
  fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

  @After
  fun reset() = Dispatchers.resetMain()

  private fun model() = MainViewModel(saved, CompletableDeferred(session)) { }

  @Test
  fun `a link waits for a sign-in, across the process`() {
    model().open("immich://memory")
    assertEquals(Route.Memory(), model().state.value?.pending)
    session.state.value = SessionState.Expired(active.session.account)
    assertEquals(Route.Memory(), model().state.value?.pending)
  }

  @Test
  fun `where someone wanted to go is not where the next one is taken`() {
    for (end in listOf(SessionState.SignedOut, SessionState.Expired(active.session.account))) {
      session.state.value = SessionState.SignedOut
      val model = model()
      model.open("immich://memory")
      session.state.value = active
      assertEquals(null, model.state.value?.pending)
      session.state.value = end
      assertEquals(null, model.state.value?.pending)
    }
  }

  @Test
  fun `pages are opened once and closed from the top, and come back after the process`() {
    val model = model()
    model.push(Route.Settings)
    model.push(Route.Settings)
    model.push(Route.HeaderSettings("https://nas:443"))
    assertEquals(listOf(Route.Settings, Route.HeaderSettings("https://nas:443")), model().state.value?.pages)
    model.pop()
    assertEquals(listOf<Route>(Route.Settings), model.state.value?.pages)
  }
}
