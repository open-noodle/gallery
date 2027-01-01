package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.GridPlace
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.SearchRecent
import de.opennoodle.gallery.core.rest.search.SearchRecents
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

/** The session follows the navigation's search: its answer in the page's grid, and the page back where it stood. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchSessionTest {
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

  private class Grid : GridPlace {
    val shown = mutableListOf<TimelineAnchor>()
    override val wasMoved = false
    override fun position() = TimelineAnchor(RowKey(0, 3), 7, 0)
    override fun show(anchor: TimelineAnchor) {
      shown += anchor
    }
  }

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  private fun TimelineSource.size() = (state.value as TimelineState.Ready).snapshot.size

  @Test
  fun `the album page's grid shows the answer, keeps what is asked, and comes back where it stood`() = runTest {
    val work = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val pages = PageTimelines(Port(), work)
    val album = pages.of(4).open(TimelineScope.Album(RemoteId(1, 1)))!!
    work.launch { album.state.collect {} }
    val grid = Grid()
    pages.attach(4, grid)
    val server = Server()
    val saved = mutableListOf<String>()
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, server, inside, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), warmed = warmed)
      },
      save = { saved += it },
    )
    val at = SearchAt(Tab.Photos, 1, 4, PageSearch.encode(SearchScope.Album("${RemoteId(1, 1)}")), anchor = SearchAnchor(0, 2, 5, 0))
    session.follow(at)
    advanceUntilIdle()
    assertEquals("asking nothing, the album keeps its own photos", 3, album.size())

    session.model.value!!.update { it.place(PlacePick("Japan")) }
    advanceUntilIdle()
    assertEquals("the first filter swaps the answer in", 1, album.size())
    assertEquals("the navigation keeps it", SearchState().place(PlacePick("Japan")), PageSearch.stateOf(at.copy(state = saved.last())))

    // The navigation, saved and restored, says the same: nothing is asked again.
    val asked = server.asked.size
    session.follow(at.copy(state = saved.last()))
    advanceUntilIdle()
    assertEquals(asked, server.asked.size)

    // What the navigation asks now, from elsewhere, is what the engine asks.
    val other = SearchState().place(PlacePick("Chile"))
    session.follow(at.copy(state = PageSearch.encode(other)))
    advanceUntilIdle()
    assertEquals(other, session.model.value!!.state.value)

    session.follow(null)
    advanceUntilIdle()
    assertEquals("the page's own photos", 3, album.size())
    assertEquals("where its grid stood when the first filter took its place", TimelineAnchor(RowKey(0, 3), 7, 0), grid.shown.last())
    assertEquals("each answer opens somewhere: Japan, Chile", 2, grid.shown.size - 1)
    assertNull(session.model.value)
    work.cancel()
  }

  @Test
  fun `the navigation's late word of an earlier filter does not take back a newer one`() = runTest {
    val work = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val pages = PageTimelines(Port(), work)
    val saved = mutableListOf<String>()
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, Server(), inside, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), warmed = warmed)
      },
      save = { saved += it },
    )
    val at = SearchAt(Tab.Photos, 1, 4, PageSearch.encode(SearchScope.Album("${RemoteId(1, 1)}")))
    session.follow(at)
    advanceUntilIdle()
    val model = session.model.value!!
    // Two taps, before the navigation has passed on the first.
    model.update { it.place(PlacePick("Japan")) }
    advanceUntilIdle()
    model.update { it.place(PlacePick("Chile")) }
    advanceUntilIdle()
    assertEquals(2, saved.size)
    val chile = SearchState().place(PlacePick("Chile"))
    session.follow(at.copy(state = saved[0]))
    advanceUntilIdle()
    assertEquals(chile, model.state.value)
    session.follow(at.copy(state = saved[1]))
    advanceUntilIdle()
    assertEquals(chile, model.state.value)
    assertEquals("nothing older was saved again", PageSearch.encode(chile), saved.last())
    work.cancel()
  }

  /** Answers Japan only once let through, so that what shows in between is seen. */
  private class Held(private val of: Server) : SearchServer by of {
    val japan = kotlinx.coroutines.CompletableDeferred<Unit>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> {
      if (params.country != null) japan.await()
      return of.timeBuckets(params, order, byUpload)
    }
  }

  /**
   * Given an album page with three photos of its own, when search opens on it asking nothing, then the page keeps its photos, its
   * grid is not moved, and the count is the page's; the search's answer to nothing never takes their place, also while the first filter
   * is asked; the filter's answer swaps in; clearing everything gives the page's photos back where they stood; a new sort asks too; and a
   * selection that never met results stays when the search ends, while one made among results goes with them.
   */
  @Test
  fun `opening search asks nothing, the page keeps its photos until something is asked, and gets them back when it is cleared`() = runTest {
    val work = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val pages = PageTimelines(Port(), work)
    val album = pages.of(4).open(TimelineScope.Album(RemoteId(1, 1)))!!
    work.launch { album.state.collect {} }
    val grid = Grid()
    pages.attach(4, grid)
    val server = Held(Server())
    var cleared = 0
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, server, inside, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), warmed = warmed)
      },
      clearSelection = { cleared++ },
    )
    val at = SearchAt(Tab.Photos, 1, 4, PageSearch.encode(SearchScope.Album("${RemoteId(1, 1)}")))
    session.follow(at)
    advanceUntilIdle()
    assertEquals("the page's own photos", 3, album.size())
    assertEquals("nothing is shown in their place", null, pages.shownOn(4))
    assertEquals("the grid stays where it stands", emptyList<TimelineAnchor>(), grid.shown)
    assertEquals(true, session.showsPage.value)
    assertEquals("the page's own count", 3, pages.ownOn(4)!!.size())

    // The first filter: the page's photos stay until its answer; the answer to nothing never shows.
    val model = session.model.value!!
    model.update { it.place(PlacePick("Japan")) }
    advanceUntilIdle()
    assertEquals(false, session.showsPage.value)
    assertEquals("asked, not answered: the page's photos stay", 3, album.size())
    server.japan.complete(Unit)
    advanceUntilIdle()
    assertEquals("Japan's answer", 1, album.size())
    val nearest = TimelineAnchor(RowKey(0x7000, 0), LocalDate.of(2024, 6, 3).toEpochDay().toInt(), TimelineAnchor.UNDER_HEADER)
    assertEquals("opened at its photo closest to where the page stood", listOf(nearest), grid.shown)

    // Everything cleared: the page's photos, where the grid stood when the filter came.
    model.update { SearchState() }
    advanceUntilIdle()
    assertEquals(3, album.size())
    assertEquals(null, pages.shownOn(4))
    assertEquals(TimelineAnchor(RowKey(0, 3), 7, 0), grid.shown.last())
    assertEquals(true, session.showsPage.value)

    // A sort is asked too.
    model.update { it.order(SearchOrder.Oldest) }
    advanceUntilIdle()
    assertEquals(2, album.size())
    assertEquals(false, session.showsPage.value)

    session.follow(null)
    advanceUntilIdle()
    assertEquals("results were shown: what was selected among them goes", 1, cleared)
    assertEquals(3, album.size())

    // Opened and ended asking nothing: a selection on the page's photos stays, and the grid never moved.
    val before = grid.shown.size
    session.follow(at)
    advanceUntilIdle()
    session.follow(null)
    advanceUntilIdle()
    assertEquals(1, cleared)
    assertEquals(before, grid.shown.size)
    work.cancel()
  }

  @Test
  fun `a search is kept among the recents when it ends or moves, once, and the field empties when it ends`() = runTest {
    val work = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val kept = mutableListOf<SearchRecents>()
    val typing = TypingModel(work).apply { keep = { kept += it } }
    val session = SearchSession(
      work, PageTimelines(Port(), work),
      open = { scope, state, warmed, inside ->
        SearchModel(scope, Server(), inside, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), warmed = warmed)
      },
      typing = typing,
    )
    val album = SearchAt(Tab.Photos, 1, 4, PageSearch.encode(SearchScope.Album("al")))
    val japan = SearchState().place(PlacePick("Japan"))
    session.follow(album)
    session.follow(album.copy(state = PageSearch.encode(japan)))
    advanceUntilIdle()
    assertEquals("a change on its page keeps nothing", emptyList<SearchRecents>(), kept)

    // Moved to the Library: the album's search is a recent.
    val library = SearchAt(Tab.Photos, 0, PageSearch.photosRoot, PageSearch.encode(SearchScope.Photos()), PageSearch.encode(japan.submit("dogs")))
    session.follow(library)
    advanceUntilIdle()
    assertEquals(listOf(SearchRecent(japan.filters)), kept.single().searches)

    typing.type("ca")
    session.follow(null)
    advanceUntilIdle()
    assertEquals(listOf(SearchRecent(japan.filters, Query.Text("dogs")), SearchRecent(japan.filters)), kept.last().searches)
    assertEquals(2, kept.size)
    assertEquals("the field empties when the search ends", "", typing.text.value)
    work.cancel()
  }

  @Test
  fun `a scope this version cannot read is no search`() = runTest {
    val work = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    var opened = 0
    val session = SearchSession(work, PageTimelines(Port(), work), open = { _, _, _, _ -> opened++; null })
    session.follow(SearchAt(Tab.Photos, 0, -1, """{"type":"Elsewhere"}"""))
    assertEquals(0, opened)
    assertNull(session.at.value)
    work.cancel()
  }
}
