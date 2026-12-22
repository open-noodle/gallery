package de.opennoodle.gallery.app

import org.junit.Assert.assertNull
import kotlinx.serialization.json.Json
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.SearchStopAt
import android.view.TextureView
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.viewer.Clip
import de.opennoodle.gallery.feature.viewer.KeptClip
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import kotlinx.coroutines.launch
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

  private val notices = mutableListOf<LinkNotice>()
  private val unsupported get() = notices.count { it == LinkNotice.Unsupported }
  private val id = RemoteId(1, 2)
  private var readOnly = false

  /** As the app will be once a slice has a page for albums. */
  private fun model() = MainViewModel(saved, CompletableDeferred(session), { it is Route.Album }, { readOnly }) { notices += it }

  private class FakeClip : Clip {
    var released = 0
    override fun start(into: TextureView, listener: Clip.Listener) = Unit
    override fun detach() = Unit
    override fun play(on: Boolean) = Unit
    override val isPlaying = true
    override fun loop(on: Boolean) = Unit
    override fun mute(on: Boolean) = Unit
    override val position = 0L
    override val duration = 0L
    override fun seek(to: Long) = Unit
    override fun release() {
      released++
    }
  }

  private val clip = FakeClip()

  /** A window that is being made again left its video. */
  private fun MainViewModel.keep() =
    keptClip.put(KeptClip.Kept(clip, AssetRef(RowKey(0, 1), id, null), original = false, muted = false, waits = false))

  @Test
  fun `a video kept for the next window goes with the activity`() {
    val store = ViewModelStore()
    val model = model().also { store.put("main", it) }
    model.keep()
    assertEquals(0, clip.released)
    store.clear()
    assertEquals(1, clip.released)
  }

  @Test
  fun `a video kept for the next window goes with its account`() {
    session.state.value = active
    val model = model()
    model.keep()
    assertEquals(0, clip.released)
    session.state.value = SessionState.Expired(active.session.account)
    assertEquals(1, clip.released)
  }

  private val MainViewModel.routes get() = state.value?.navigation?.pages?.map { it.route }

  @Test
  fun `a link waits for a sign-in, across the process`() {
    model().open("immich://album?id=$id")
    assertEquals(Route.Album(id), model().state.value?.pending)
    session.state.value = SessionState.Expired(active.session.account)
    assertEquals(Route.Album(id), model().state.value?.pending)
    assertEquals(emptyList<Route>(), model().routes)
  }

  @Test
  fun `a link that waited is opened once somebody is signed in, and only once`() {
    model().open("immich://album?id=$id")
    val after = model()
    session.state.value = active
    assertEquals(listOf<Route>(Route.Album(id)), after.routes)
    assertEquals(null, after.state.value?.pending)
    after.navigate { it.back()!! }
    assertEquals(emptyList<Route>(), model().routes)
  }

  @Test
  fun `the next account is never shown the pages of the one before, not even before they are cleared`() {
    session.state.value = active
    val model = model()
    model.navigate { it.push(Route.Album(id)) }
    val seen = mutableListOf<MainState>()
    val watch = kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher()).launch { model.state.collect { it?.let(seen::add) } }
    val next = SessionState.Active(Session(AccountKey(RemoteId(0, 2), "b"), 2))
    session.state.value = next
    model.navigate { it.select(Tab.Library, Policy()) }
    watch.cancel()
    assertEquals(emptyList<MainState>(), seen.filter { it.session == next && it.navigation.pages.isNotEmpty() })
    assertEquals(emptyList<Route>(), model.routes)
    assertEquals(Tab.Library, model.state.value?.navigation?.tab)
  }

  @Test
  fun `a link opens above wherever the user is`() {
    session.state.value = active
    val model = model()
    model.navigate { it.select(Tab.Library, Policy()) }
    model.open("immich://album?id=$id")
    assertEquals(Tab.Library, model.state.value?.navigation?.tab)
    assertEquals(listOf<Route>(Route.Album(id)), model.routes)
  }

  @Test
  fun `a link to what has no page yet opens nothing, now or after sign-in`() {
    session.state.value = active
    val model = model()
    model.open("immich://memory")
    assertEquals(1, unsupported)
    session.state.value = SessionState.SignedOut
    model.open("immich://memory")
    assertEquals(1, unsupported)
    session.state.value = active
    assertEquals(2, unsupported)
    assertEquals(emptyList<Route>(), model.routes)
    model.open("immich://nothing")
    assertEquals(3, unsupported)
  }

  @Test
  fun `a link to the start opens nothing and is no problem`() {
    session.state.value = active
    val model = model()
    model.navigate { it.select(Tab.Library, Policy()) }
    model.open("https://my.immich.app/")
    assertEquals(Tab.Library, model.state.value?.navigation?.tab)
    assertEquals(emptyList<Route>(), model.routes)
    assertEquals(emptyList<LinkNotice>(), notices)
  }

  @Test
  fun `what does not open is said once, and the page shows it until it is seen`() {
    session.state.value = active
    val model = model()
    model.open("immich://nothing")
    assertEquals(LinkNotice.Unsupported, model.notice.value)
    model.noticed()
    assertEquals(null, model.notice.value)
    model.tell(LinkNotice.NotHere)
    assertEquals(LinkNotice.NotHere, model.notice.value)
    assertEquals(listOf(LinkNotice.Unsupported, LinkNotice.NotHere), notices)
  }

  @Test
  fun `in read-only mode somebody else has the phone, so no link and nothing shared opens, now or after sign-in`() {
    session.state.value = active
    readOnly = true
    val model = model()
    model.open("immich://album?id=$id")
    model.open(Route.Album(id))
    assertEquals(emptyList<Route>(), model.routes)
    assertEquals(listOf(LinkNotice.ReadOnly, LinkNotice.ReadOnly), notices)
    session.state.value = SessionState.SignedOut
    model.open("immich://album?id=$id")
    session.state.value = active
    assertEquals(emptyList<Route>(), model.routes)
    assertEquals(LinkNotice.ReadOnly, notices.last())
    readOnly = false
    model.open("immich://album?id=$id")
    assertEquals(listOf<Route>(Route.Album(id)), model.routes)
  }

  @Test
  fun `where someone was, or wanted to go, is not where the next one is taken`() {
    for (end in listOf(SessionState.SignedOut, SessionState.Expired(active.session.account), SessionState.Active(Session(AccountKey(RemoteId(0, 2), "b"), 2)))) {
      session.state.value = active
      val model = model()
      model.navigate { it.select(Tab.Library, Policy()).push(Route.Settings) }
      session.state.value = end
      assertEquals("$end", Navigation(), model.state.value?.navigation)
      assertEquals(null, model.state.value?.pending)
    }
  }

  @Test
  fun `the same account signing in again is where it was`() {
    session.state.value = active
    val model = model()
    model.navigate { it.select(Tab.Library, Policy()) }
    session.state.value = SessionState.Active(Session(active.session.account, 2))
    assertEquals(Tab.Library, model.state.value?.navigation?.tab)
  }

  @Test
  fun `tab, search and pages come back after the process`() {
    session.state.value = active
    model().navigate { it.select(Tab.Spaces, Policy()).push(Route.Settings).push(Route.HeaderSettings("https://nas:443")) }
    val navigation = model().state.value!!.navigation
    assertEquals(Tab.Spaces, navigation.tab)
    assertEquals(listOf(Route.Settings, Route.HeaderSettings("https://nas:443")), navigation.pages.map { it.route })
    model().navigate { it.push(Route.Album(RemoteId(1, 1))).let { on -> on.search(SearchAt(on.tab, on.pages.size, on.topPage, "{}", "{\"q\":1}"), Policy()) } }
    val searched = model().state.value!!.navigation
    assertEquals("on its page, at its depth", searched.pages.last().id, searched.search?.page)
    assertEquals("{\"q\":1}", searched.search?.state)
  }

  @Test
  fun `a search saved on another page than the top one does not come back, nor in read-only mode`() {
    session.state.value = active
    saved["navigation"] = Json.encodeToString(Navigation(Tab.Photos, SearchAt(Tab.Photos, 1, 5, "{}")))
    assertNull(model().state.value?.navigation?.search)
    saved["navigation"] = Json.encodeToString(Navigation(Tab.Photos, SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}")))
    assertEquals(Page.rootOf(Tab.Photos), model().state.value?.navigation?.search?.page)
  }

  @Test
  fun `each change is followed by what the session's search sets, and the way back it keeps comes back after the process`() {
    session.state.value = active
    val model = model()
    val stop = SearchStopAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}")
    // As search does it: a page pushed over the search's page takes the search along.
    model.follows = { before, after -> if (before.search != null && after.search == null) after.search(SearchAt(after.tab, after.pages.size, after.topPage, "{}", trail = listOf(stop)), Policy()) else after }
    model.navigate { it.search(SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}"), Policy()) }
    model.navigate { it.push(Route.Album(RemoteId(1, 1))) }
    val moved = model().state.value!!.navigation
    assertEquals(moved.pages.single().id, moved.search?.page)
    assertEquals(listOf(stop), moved.search?.trail)
  }

  @Test
  fun `what another version of the app saved is nothing`() {
    session.state.value = active
    saved["navigation"] = """{"tab":"Wall","pages":[{"id":1,"route":{"type":"x"}}]}"""
    saved["pending"] = "[]"
    assertEquals(Navigation(), model().state.value?.navigation)
  }
}
