package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

/** The signed-in session's search outlives the window that drew it (#1474), and ends with the session or by the navigation. */
@RunWith(AndroidJUnit4::class)
class SearchSessionsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  /** Answers a browse in one month: two photos unfiltered, one with a country. */
  private class Server : SearchServer {
    val asked = mutableListOf<String?>()
    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>) = OptionsPart()
    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> {
      asked += params.country
      return listOf(SearchBucket("2024-06-01", if (params.country == null) 2 else 1))
    }

    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = List(if (params.country == null) 2 else 1) { i ->
      val noon = LocalDate.of(2024, 6, 3).toEpochDay() * 86_400_000
      SearchHit(UUID(0x7000L + i, i.toLong()).toString(), null, false, noon, false, null, null, null, "timeline", 1f)
    }

    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  /** The album's own three photos. */
  private class Own : TimelineSource {
    override val scope: TimelineScope = TimelineScope.Album(RemoteId(1, 1))
    override val capabilities = setOf(TimelineCapability.Days)
    override val state = MutableStateFlow<TimelineState>(TimelineState.Ready(IndexSnapshot(1, 3, null, longArrayOf(1, 2, 3), IntArray(3), IntArray(3), IntArray(3), intArrayOf(0))))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  private class Port : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = Own()
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  private fun TimelineSource.size() = (state.value as TimelineState.Ready).snapshot.size

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val server = Server()
  private val pages = PageTimelines(Port(), work)
  private val one = Session(AccountKey(RemoteId(0, 1), "a"), 1)
  private val two = Session(AccountKey(RemoteId(0, 2), "b"), 1)
  private val sessions = MutableStateFlow<SessionState>(SessionState.Active(one))
  private val at = SearchAt(Tab.Photos, 1, 4, PageSearch.encode(SearchScope.Album("${RemoteId(1, 1)}")))
  private val japan = SearchState().place(PlacePick("Japan"))
  private lateinit var album: TimelineSource
  private lateinit var searches: SearchSessions

  @Before
  fun start() {
    album = pages.of(4).open(TimelineScope.Album(RemoteId(1, 1)))!!
    work.launch { album.state.collect {} }
    searches = SearchSessions(work, sessions) { _, inside, save ->
      SearchSession(
        inside, pages,
        open = { scope, state, warmed, model ->
          SearchModel(scope, server, model, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), warmed = warmed)
        },
        save = save,
      )
    }
  }

  @After
  fun end() = work.cancel()

  private fun filter(search: SearchSession, place: String) {
    compose.runOnIdle { search.model.value!!.update { it.place(PlacePick(place)) } }
    compose.waitForIdle()
  }

  @Test
  fun `a search outlives the window that drew it, and its navigation still ends it`() {
    var nav = Navigation(search = at)
    var drawn by mutableStateOf(true)
    var search: SearchSession? = null
    compose.setContent { if (drawn) search = rememberSessionSearch(searches, one) { change -> nav = change(nav) } }
    compose.runOnIdle { search!!.follow(at) }
    val first = search!!
    filter(first, "Japan")
    assertEquals("the first filter swaps the answer in", 1, album.size())
    assertEquals("the navigation keeps it", japan, PageSearch.stateOf(nav.search!!))
    val asked = server.asked.size

    compose.runOnIdle { drawn = false }
    compose.waitForIdle()
    assertNotNull("the window going ends nothing", first.at.value)
    assertEquals("the page keeps the answer", 1, album.size())

    compose.runOnIdle { drawn = true }
    compose.waitForIdle()
    assertSame("the new window finds the same search", first, search)
    // What the new window's navigation says, as the app passes it on.
    compose.runOnIdle { first.follow(nav.search) }
    compose.waitForIdle()
    assertEquals("nothing is asked again", asked, server.asked.size)
    assertEquals("the viewer pages through the answer", 1, pages.viewing().open(TimelineScope.Album(RemoteId(1, 1)))!!.size())

    compose.runOnIdle { drawn = false }
    compose.waitForIdle()
    filter(first, "Chile")
    assertEquals("with no window, what is asked is saved nowhere", japan, PageSearch.stateOf(nav.search!!))

    compose.runOnIdle { first.follow(null) }
    compose.waitForIdle()
    assertEquals("a window whose navigation has no search ends it: the page's own photos", 3, album.size())
  }

  @Test
  fun `a session that ends or changes ends its search, and the next one gets its own`() {
    compose.setContent { }
    lateinit var first: SearchSession
    compose.runOnIdle {
      first = searches.of(one)
      first.follow(at)
    }
    filter(first, "Japan")
    assertEquals(1, album.size())

    compose.runOnIdle { sessions.value = SessionState.Active(two) }
    compose.waitForIdle()
    assertNull("another account ends it", first.at.value)
    assertEquals("the page's own photos", 3, album.size())

    lateinit var second: SearchSession
    compose.runOnIdle { second = searches.of(two) }
    assertNotSame(first, second)
    assertSame("one search a session", second, searches.of(two))
    compose.runOnIdle { second.follow(at) }
    filter(second, "Japan")
    assertEquals(1, album.size())

    compose.runOnIdle { sessions.value = SessionState.SignedOut }
    compose.waitForIdle()
    assertNull("signing out ends it", second.at.value)
    assertEquals(3, album.size())
  }

  @Test
  fun `a window gone takes its moves back from the session's typing, and leaves those of a window drawn since`() {
    compose.setContent { }
    lateinit var search: SearchSession
    compose.runOnIdle { search = searches.of(one) }
    val typing = search.typing
    fun moving() = SearchMoving(search, {}, scopeOf = { null }, library = { SearchScope.Photos() }, libraryAnchor = { null }, spaces = { SearchSpaces() })
    val gone = moving()
    val drawn = moving()
    gone.wire(typing)
    drawn.wire(typing)
    val translate = typing.translate

    gone.unwire(typing)
    assertNotNull("the window drawn now keeps its moves", typing.back)
    assertNotNull(typing.moveScope)
    assertSame(translate, typing.translate)

    drawn.unwire(typing)
    assertNull("nothing of a window that is gone", typing.back)
    assertNull(typing.moveScope)
    assertNotSame(translate, typing.translate)
  }
}
