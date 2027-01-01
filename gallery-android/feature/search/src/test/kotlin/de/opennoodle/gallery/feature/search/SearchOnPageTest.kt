package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.PageTimeline
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.OptionsPart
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

/**
 * Search on a page end to end: a search's engine asks the server, its answer becomes the search timeline, and a page's grid is handed that
 * timeline in place of its own photos, keeping its photos until the first answer and reading pages as it scrolls.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchOnPageTest {
  /** A Gallery that answers as the server does: pages of the size asked for, months with their counts. */
  private class Server : SearchServer {
    val pages = mutableListOf<Int>()
    val firstPage = CompletableDeferred<Unit>()

    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true)
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>) = OptionsPart()
    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean) = listOf(SearchBucket("2024-06-01", 5))
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null

    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int): SearchPage {
      pages += page
      if (page == 1) firstPage.await()
      val hits = List(size) { i ->
        val n = page * 1_000 + i
        val noon = LocalDate.of(2024, 6, 1).atStartOfDay().toEpochSecond(java.time.ZoneOffset.UTC) * 1000
        SearchHit(UUID(0x3000L + n, n.toLong()).toString(), null, false, noon, false, null, null, null, "timeline", 1f, takenAt = noon)
      }
      return SearchPage(hits, if (page < 4) page + 1 else null)
    }
  }

  /** The Photos tab's own photos. */
  private class Own : TimelineSource {
    override val scope = TimelineScope.Main()
    override val capabilities = setOf(TimelineCapability.Days)
    override val state: StateFlow<TimelineState> = MutableStateFlow(TimelineState.Ready(IndexSnapshot(1, 3, null, longArrayOf(1, 2, 3), IntArray(3), IntArray(3), IntArray(3), intArrayOf(0))))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  @Test
  fun `a text search stands in the page's grid, after the page's photos, and reads its pages as the grid reaches them`() = runTest {
    val server = Server()
    // Not the background scope, whose work the test's clock does not wait for.
    val work = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val page = PageTimeline(Own(), work)
    val hearts = MutableSharedFlow<Mutation.SetFavorite>()
    work.launch { page.state.collect {} }
    val model = SearchModel(
      SearchScope.Photos(), server, work, SearchState().submit("dogs"), Settings(), "me", MutableStateFlow(true),
      today = { LocalDate.of(2026, 12, 5) }, timing = SearchTiming(0, 0), beside = page.own.scope, favorites = hearts,
    )
    work.launch { model.index.filterNotNull().collect { page.show(it) } }
    runCurrent()
    fun rows() = (page.state.value as TimelineState.Ready).snapshot.size
    assertEquals("the page's photos stay while the search is asked", 3, rows())

    server.firstPage.complete(Unit)
    advanceUntilIdle()
    val index = model.index.value!!
    assertEquals(TimelineScope.Main(), index.scope)
    assertEquals("the first page and one ahead", listOf(1, 2), server.pages)
    assertEquals(200, rows())
    assertEquals("ranked: the grid draws no dates", TimelineOrder.Ranked, (page.state.value as TimelineState.Ready).snapshot.order)

    // The grid draws row 150: its picture is asked of the search, which reads on.
    val shown = (page.state.value as TimelineState.Ready).snapshot
    assertEquals(1, page.details(listOf(shown.key(150))).size)
    advanceUntilIdle()
    assertEquals(listOf(1, 2, 3, 4), server.pages)
    assertEquals(400, rows())

    // A heart given anywhere in the app shows on the page's grid.
    fun flags() = (page.state.value as TimelineState.Ready).snapshot.flags[150]
    assertEquals(0, flags() and TileFlags.FAVORITE)
    hearts.emit(Mutation.SetFavorite(listOf(index.idOf(shown.key(150))!!), true))
    advanceUntilIdle()
    assertEquals(TileFlags.FAVORITE, flags() and TileFlags.FAVORITE)

    page.show(null)
    advanceUntilIdle()
    assertEquals("the search ends: the page's own photos", 3, rows())
    model.close()
    work.cancel()
  }
}
