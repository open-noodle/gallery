package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** The rules of `search_state_rules_test.dart`, `search_scope_params_test.dart` and `search_providers_test.dart`. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchRulesTest {
  private val gallery = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)
  private val day = LocalDate.of(2026, 10, 23)

  // ---- the state

  @Test
  fun `a new query starts at Relevance, which stays until the query changes, and goes to Newest without one`() {
    val oldest = SearchState().order(SearchOrder.Oldest)
    val asked = oldest.submit("beach")
    assertEquals(SearchOrder.Relevance, asked.order)
    assertEquals(SearchOrder.Oldest, asked.order(SearchOrder.Oldest).submit("beach").order)
    assertEquals(SearchOrder.Newest, asked.clearQuery().order)
    assertEquals(SearchOrder.Oldest, asked.order(SearchOrder.Oldest).clearQuery().order)
    assertEquals("Relevance cannot be picked without a query", SearchOrder.Newest, SearchState().order(SearchOrder.Relevance).order)
    assertEquals("an empty submit clears", Query.None, asked.submit("  ").query)
  }

  @Test
  fun `a tag and Untagged exclude each other`() {
    val tagged = SearchState().toggleTag(TagPick("t", "beach"))
    assertTrue(tagged.untagged(true).filters.tags.isEmpty())
    assertFalse(tagged.untagged(true).toggleTag(TagPick("u", "food")).filters.untagged)
  }

  @Test
  fun `a reference photo sets Photos only and Relevance, replaces a text query, and takes its Photos only away again`() {
    val similar = SearchState().submit("dog").similarTo("a")
    assertEquals(Query.SimilarTo("a"), similar.query)
    assertEquals(MediaFilter.Photos, similar.filters.media)
    assertEquals(SearchOrder.Relevance, similar.order)
    assertEquals(MediaFilter.All, similar.clearQuery().filters.media)
    assertEquals(Query.Text("cat"), similar.submit("cat").query)
    assertEquals("a text query leaves Photos only as it was", MediaFilter.Photos, SearchState().media(MediaFilter.Photos).submit("x").clearQuery().filters.media)
  }

  @Test
  fun `one period at a time, and Clear all clears the query too`() {
    val state = SearchState().date(DateFilter.Year(2024)).date(DateFilter.Custom(from = LocalDate.of(2024, 3, 1).toEpochDay()))
    assertTrue(state.filters.date is DateFilter.Custom)
    assertTrue(state.submit("x").togglePerson(PersonPick("p", "P")).cleared().isEmpty)
  }

  @Test
  fun `the state survives being saved`() {
    val state = SearchState().submit("x").togglePerson(PersonPick("person:1", "Anna", "1", "user-person")).date(DateFilter.Quick(QuickRange.ThisWeek))
      .camera(CameraPick("Sony")).text(TextFilters(ocr = "menu")).album(AlbumFilter.NotInAlbum)
    assertEquals(state, Json.decodeFromString<SearchState>(Json.encodeToString(state)))
  }

  // ---- favorites (specs/2026-12-05-shared-favorites-design.md)

  @Test
  fun `favorites are everything, one's own, or also those members share`() {
    assertEquals(FavoritesFilter.All, Filters().favorites)
    for (choice in FavoritesFilter.entries) assertEquals(choice, SearchState().favorites(choice).filters.favorites)
    val shared = SearchState().favorites(FavoritesFilter.Shared)
    assertTrue(shared.filters.favoritesOnly && shared.filters.sharedFavorites)
    assertEquals("the switch alone is one's own", FavoritesFilter.Mine, shared.favoritesOnly(true).filters.favorites)
    assertTrue("nothing is left of it", shared.favoritesOnly(false).isEmpty)
  }

  @Test
  fun `shared favorites are on the timeline and archived photos are not, so the one chosen last holds`() {
    val shared = SearchState().archivedOnly(true).favorites(FavoritesFilter.Shared)
    assertFalse(shared.filters.archivedOnly)
    val archived = shared.archivedOnly(true)
    assertTrue(archived.filters.archivedOnly)
    assertEquals(FavoritesFilter.Mine, archived.filters.favorites)
    assertTrue("one's own can be archived", archived.favorites(FavoritesFilter.Mine).filters.archivedOnly)
    assertEquals("and they stay one's own after it", FavoritesFilter.Mine, archived.archivedOnly(false).filters.favorites)
  }

  @Test
  fun `only Photos and a space ask for shared favorites`() {
    val shared = SearchState().favorites(FavoritesFilter.Shared)
    val photos = paramsOf(SearchScope.Photos(), shared, gallery, day)
    assertEquals(listOf(true, true, true), listOf(photos.isFavorite, photos.withSharedFavorites, photos.withSharedSpaces))
    val space = paramsOf(SearchScope.Space("s"), shared, gallery, day)
    assertEquals(listOf(true, true, "s"), listOf(space.isFavorite, space.withSharedFavorites, space.spaceId))
    for (scope in listOf(
      SearchScope.Album("a"), SearchScope.SpaceAlbum("a"), SearchScope.Favorites, SearchScope.Videos, SearchScope.Archive("me"), SearchScope.Place("Kyoto"),
      SearchScope.PersonalPerson("p"), SearchScope.SpacePerson("s", "p"), SearchScope.RecentlyAdded("me"), SearchScope.RecentlyTaken("me"),
    )) {
      val p = paramsOf(scope, shared, gallery, day)
      assertNull("$scope", p.withSharedFavorites)
      assertEquals("$scope", true, p.isFavorite)
    }
    for (scope in listOf(SearchScope.Photos(), SearchScope.Space("s"))) {
      assertNull("$scope", paramsOf(scope, SearchState().favorites(FavoritesFilter.Mine), gallery, day).withSharedFavorites)
      assertNull("stock, $scope", paramsOf(scope, shared, gallery, day).upstreamOnly().withSharedFavorites)
      // A server from before favorites were per user has none to share.
      assertNull("older, $scope", paramsOf(scope, shared, gallery.copy(viewerFavorites = false), day).withSharedFavorites)
    }
    assertEquals(true, paramsOf(SearchScope.Photos(), shared.submit("beach"), gallery, day).withSharedFavorites)
    assertNull("written past the setters", paramsOf(SearchScope.Photos(), SearchState(shared.filters.copy(archivedOnly = true)), gallery, day).withSharedFavorites)
  }

  @Test
  fun `shared favorites go out on the timeline and in bodies, and only then`() {
    val shared = paramsOf(SearchScope.Photos(), SearchState().favorites(FavoritesFilter.Shared), gallery, day)
    val mine = paramsOf(SearchScope.Photos(), SearchState().favoritesOnly(true), gallery, day)
    assertEquals(true, LiveSearchServer.timelineQuery(shared, SearchOrder.Newest, false).toMap()["withSharedFavorites"])
    assertNull(LiveSearchServer.timelineQuery(mine, SearchOrder.Newest, false).toMap()["withSharedFavorites"])
    assertEquals("true", LiveSearchServer.optionsBody(shared, emptySet())["withSharedFavorites"].toString())
    assertFalse("withSharedFavorites" in LiveSearchServer.optionsBody(mine, emptySet()))
  }

  @Test
  fun `a search recalled or restored where there is no such choice is one's own`() {
    val shared = SearchState().favorites(FavoritesFilter.Shared).minRating(3)
    for (scope in listOf(SearchScope.Photos(), SearchScope.Space("s"))) assertEquals(shared, shared.fitted(scope))
    val album = shared.fitted(SearchScope.Album("a")).filters
    assertEquals(FavoritesFilter.Mine to 3, album.favorites to album.minRating)
  }

  @Test
  fun `shared favorites are stored only while on, and an older app reads them as its own`() {
    val shared = SearchState().favorites(FavoritesFilter.Shared)
    val json = Json.encodeToString(shared)
    assertEquals(shared, Json.decodeFromString<SearchState>(json))
    assertTrue(json.contains("\"favoritesOnly\":true"))
    assertFalse(Json.encodeToString(SearchState().favoritesOnly(true)).contains("sharedFavorites"))
  }

  // ---- dates

  @Test
  fun `a localTakenRange server gets midnight UTC of the first day and of the day after the last`() {
    val p = paramsOf(SearchScope.Photos(), SearchState().date(DateFilter.Month(2024, 2)), gallery, day, ZoneId.of("Europe/Berlin"))
    assertEquals("2024-02-01T00:00:00.000Z", SearchParams.instant(p.takenAfter!!))
    assertEquals("2024-03-01T00:00:00.000Z", SearchParams.instant(p.takenBefore!!))
  }

  @Test
  fun `another server gets the start and end of the days here, both included`() {
    val p = paramsOf(SearchScope.Photos(), SearchState().date(DateFilter.Year(2024)), gallery.copy(localTakenRange = false), day, ZoneId.of("Europe/Berlin"))
    assertEquals("2023-12-31T23:00:00.000Z", SearchParams.instant(p.takenAfter!!))
    assertEquals("2024-12-31T22:59:59.999Z", SearchParams.instant(p.takenBefore!!))
  }

  @Test
  fun `a range with one end is open at the other, and quick ranges end today`() {
    val from = paramsOf(SearchScope.Photos(), SearchState().date(DateFilter.Custom(from = LocalDate.of(2024, 5, 2).toEpochDay())), gallery, day, ZoneOffset.UTC)
    assertNull(from.takenBefore)
    assertEquals("2024-05-02T00:00:00.000Z", SearchParams.instant(from.takenAfter!!))
    val week = DateFilter.Quick(QuickRange.ThisWeek).resolve(day)
    assertEquals(LocalDate.of(2026, 10, 19), week.first)
    assertEquals(day, week.last)
    assertEquals(LocalDate.of(2026, 1, 1), DateFilter.Quick(QuickRange.ThisYear).resolve(day).first)
  }

  // ---- scopes

  @Test
  fun `a screen's own filter is never the user's to change`() {
    val state = SearchState().place(PlacePick("Japan", city = "Kyoto")).favoritesOnly(false).media(MediaFilter.Photos)
    assertEquals("Lisbon", paramsOf(SearchScope.Place("Lisbon"), state, gallery, day).city)
    assertEquals(true, paramsOf(SearchScope.Favorites, state, gallery, day).isFavorite)
    assertEquals(SearchKind.Video, paramsOf(SearchScope.Videos, state, gallery, day).type)
    val album = paramsOf(SearchScope.Album("a"), SearchState().album(AlbumFilter.NotInAlbum), gallery, day)
    assertNull(album.isNotInAlbum)
    assertNull(album.withSharedSpaces)
  }

  @Test
  fun `people go out as the server named them, a space's as bare space people after the page's own`() {
    val anna = PersonPick("person:1", "Anna")
    assertEquals(listOf("person:1"), paramsOf(SearchScope.Photos(), SearchState().togglePerson(anna), gallery, day).personIds)
    val space = paramsOf(SearchScope.SpacePerson("s", "pia"), SearchState().togglePerson(PersonPick("quinn", "Quinn")), gallery, day)
    assertEquals(listOf("pia", "quinn"), space.spacePersonIds)
    assertNull(space.personIds)
    assertEquals(listOf("anna", "ben"), paramsOf(SearchScope.PersonalPerson("anna"), SearchState().togglePerson(PersonPick("ben", "Ben")), gallery, day).personIds)
    assertEquals("the page's person is not added twice", listOf("anna"), paramsOf(SearchScope.PersonalPerson("anna"), SearchState().togglePerson(PersonPick("anna", "Anna")), gallery, day).personIds)
  }

  @Test
  fun `the library view narrows browsing, never a query`() {
    val scope = SearchScope.Photos(LibraryView.Spaces)
    assertEquals(LibraryView.Spaces, paramsOf(scope, SearchState(), gallery, day).libraryView)
    assertNull(paramsOf(scope, SearchState().submit("x"), gallery, day).libraryView)
  }

  @Test
  fun `a query leaves file name and description out, and Archived only leaves spaces and partners`() {
    val text = SearchState().text(TextFilters("menu", "img", "view"))
    val asked = paramsOf(SearchScope.Photos(), text.submit("x"), gallery, day)
    assertEquals("menu", asked.ocr)
    assertNull(asked.originalFileName)
    assertNull(asked.description)
    val archived = paramsOf(SearchScope.Photos(), SearchState().archivedOnly(true), gallery, day)
    assertEquals(SearchVisibility.Archive, archived.visibility)
    assertNull(archived.withSharedSpaces)
    assertNull(archived.withPartners)
  }

  @Test
  fun `Favorites spans partners and spaces only where the server allows it`() {
    assertNull(paramsOf(SearchScope.Favorites, SearchState(), gallery, day).withSharedSpaces)
    assertEquals(true, paramsOf(SearchScope.Favorites, SearchState(), gallery.copy(favoritesAcrossSpaces = true), day).withPartners)
  }

  /** As the web's tag page asks: any of its ids, the spaces' photos, and the viewer's own archived ones. */
  @Test
  fun `a tag is asked for by every id it has, and no filter replaces it`() {
    val page = SearchScope.Tag("Trips", listOf("mine", "bens"))
    val now = gallery.copy(archiveAcrossSpaces = true)
    fun ask(state: SearchState, on: SearchCapabilities = now) = paramsOf(page, state, on, LocalDate.of(2026, 10, 23))
    val asked = ask(SearchState(Filters(tags = listOf(TagPick("other", "Other")))))
    assertEquals(listOf(listOf("mine", "bens"), true, null, null), listOf(asked.tagIds, asked.withSharedSpaces, asked.visibility, asked.withPartners))
    assertEquals(false, ask(SearchState(Filters(untagged = true))).untagged)
    assertEquals("a text search wants every tag it is given", listOf("mine"), ask(SearchState(query = Query.Text("beach"))).tagIds)
    assertEquals("refused without one there", SearchVisibility.Timeline, ask(SearchState(), gallery).visibility)
  }

  @Test
  fun `a server from before per-user favorites gets favorites without partners and spaces`() {
    val state = SearchState().favoritesOnly(true)
    assertEquals(true, paramsOf(SearchScope.Photos(), state, gallery, day).withPartners)
    assertNull(paramsOf(SearchScope.Photos(), state, gallery.copy(viewerFavorites = false), day).withPartners)
    assertNull(paramsOf(SearchScope.Photos(), state, gallery.copy(viewerFavorites = false), day).withSharedSpaces)
    assertEquals(true, paramsOf(SearchScope.Photos(), SearchState(), gallery.copy(viewerFavorites = false), day).withPartners)
  }

  @Test
  fun `stock Immich is sent nothing of the fork's`() {
    val p = paramsOf(SearchScope.Photos(LibraryView.Personal), SearchState().togglePerson(PersonPick("person:1", "A")).album(AlbumFilter.InAlbum), gallery, day).upstreamOnly()
    assertEquals(emptyList<String>(), p.personIds)
    assertNull(p.withSharedSpaces)
    assertNull(p.withPartners)
    assertNull(p.libraryView)
    assertNull(p.isInAlbum)
  }

  @Test
  fun `untagged is a null list in bodies`() {
    val p = paramsOf(SearchScope.Photos(), SearchState().untagged(true), gallery, day)
    assertEquals("null", LiveSearchServer.optionsBody(p, emptySet())["tagIds"].toString())
  }

  @Test
  fun `Oldest and upload order go out on the timeline, Newest is not sent`() {
    val p = SearchParams(city = "Kyoto")
    assertEquals("asc", LiveSearchServer.timelineQuery(p, SearchOrder.Oldest, false).toMap()["order"])
    assertNull(LiveSearchServer.timelineQuery(p, SearchOrder.Newest, false).toMap()["order"])
    assertEquals("createdAt", LiveSearchServer.timelineQuery(p, SearchOrder.Newest, true).toMap()["orderBy"])
    assertNull(LiveSearchServer.timelineQuery(p, SearchOrder.Newest, false).toMap()["orderBy"])
  }

  @Test
  fun `an older server's people are their profile's token, and in a space its bare id`() {
    val profile = Json.parseToJsonElement("""{"id":"p1","type":"space-person"}""") as kotlinx.serialization.json.JsonObject
    assertEquals("space-person:p1", LiveSearchServer.fallbackFilterId("identity", profile, space = false))
    assertEquals("p1", LiveSearchServer.fallbackFilterId("identity", profile, space = true))
    assertEquals("identity", LiveSearchServer.fallbackFilterId("identity", null, space = false))
  }

  // ---- the engine

  @Test
  fun `the whole scope's availability is the unfiltered answer, kept while filters are set`() = runTest {
    val server = Fake()
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), today = { day })
    advanceUntilIdle()
    val whole = core.scopeAvailability.value
    assertTrue(whole!!.hasVideos)
    server.narrow = true
    core.update { it.place(PlacePick("Japan")) }
    advanceUntilIdle()
    assertFalse(core.options.value.availability!!.hasVideos)
    assertEquals(whole, core.scopeAvailability.value)
    core.close()
  }

  private class Fake : SearchServer {
    val asked = mutableListOf<String>()
    var capabilities = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)
    var stale = false
    var failAvailability = false
    var narrow = false
    val hold = mutableMapOf<String, CompletableDeferred<Unit>>()

    override suspend fun capabilities(): SearchCapabilities = capabilities.also { asked += "capabilities" }
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
      val name = "options ${dimensions.joinToString { it.wire }.ifEmpty { "availability" }} ${params.city}"
      asked += name
      hold[params.city]?.await()
      if (failAvailability && dimensions.isEmpty()) throw AppException(AppError.Unreachable)
      val availability = SearchAvailability(true, true, true, true, true, true, true, !narrow, true, true, true)
      return when {
        dimensions.isEmpty() -> OptionsPart(stale = stale, availability = availability)
        SearchDimension.Places in dimensions -> OptionsPart(stale = stale, countries = listOf(CountryOption(params.city ?: "all", 1, emptyList())))
        else -> OptionsPart(stale = stale, total = 1, months = emptyList(), people = emptyList(), tags = emptyList(), cameras = emptyList(), ratings = emptyList(), mediaTypes = emptyList())
      }
    }

    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean) = listOf(SearchBucket("2024-01-01", 2)).also { asked += "buckets ${params.city}" }
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null).also { asked += "smart ${params.query}" }
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null).also { asked += "metadata" }
    override suspend fun statistics(params: SearchParams): Int? = 0
  }

  @Test
  fun `changes within the pause are one round, and an older answer never replaces a newer one`() = runTest {
    val server = Fake()
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), today = { day })
    advanceUntilIdle()
    server.asked.clear()
    server.hold["Kyoto"] = CompletableDeferred()
    core.update { it.place(PlacePick("Japan", city = "Kyoto")) }
    advanceTimeBy(200)
    core.update { it.place(PlacePick("Japan", city = "Osaka")) }
    core.update { it.place(PlacePick("Japan", city = "Nara")) }
    advanceTimeBy(100)
    server.hold.getValue("Kyoto").complete(Unit)
    advanceUntilIdle()
    assertEquals("Nara", core.options.value.countries!!.single().country)
    assertTrue(server.asked.none { it.contains("Osaka") })
    assertEquals(1, server.asked.count { it == "buckets Nara" })
    assertEquals(0, server.asked.count { it == "buckets Kyoto" })
    core.close()
  }

  @Test
  fun `search that comes back with filters set asks for the whole scope once`() = runTest {
    val server = Fake().apply { narrow = true }
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), SearchState().place(PlacePick("Japan", city = "Kyoto")), today = { day })
    advanceUntilIdle()
    assertEquals(listOf("options availability Kyoto"), server.asked.filter { it.startsWith("options availability") }.take(1))
    assertTrue("the unfiltered availability was asked", server.asked.contains("options availability null"))
    assertTrue(core.scopeAvailability.value != null)
    core.close()
  }

  @Test
  fun `a stale answer is shown, and asked again after a pause that doubles`() = runTest {
    val server = Fake().apply { stale = true }
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), today = { day })
    advanceTimeBy(100)
    assertTrue(core.options.value.stale)
    assertTrue(core.options.value.availability != null)
    val first = server.asked.count { it.startsWith("options availability") }
    advanceTimeBy(2_100)
    assertEquals(first + 1, server.asked.count { it.startsWith("options availability") })
    advanceTimeBy(2_000)
    assertEquals("the second wait is twice the first", first + 1, server.asked.count { it.startsWith("options availability") })
    advanceTimeBy(2_100)
    assertEquals(first + 2, server.asked.count { it.startsWith("options availability") })
    server.stale = false
    advanceTimeBy(60_000)
    val settled = server.asked.count { it.startsWith("options availability") }
    advanceTimeBy(60_000)
    assertEquals("fresh answers end it", settled, server.asked.count { it.startsWith("options availability") })
    core.close()
  }

  @Test
  fun `stale options are asked again after 2, 4, 8 and 16 seconds, then every 30`() = runTest {
    val server = Fake().apply { stale = true }
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), today = { day })
    val at = mutableListOf<Long>()
    val seen = server.asked.size
    var counted = 0
    advanceTimeBy(1)
    counted = server.asked.drop(seen).count { it.startsWith("options availability") }
    repeat(7 * 30_000 / 100) {
      advanceTimeBy(100)
      val now = server.asked.drop(seen).count { it.startsWith("options availability") }
      if (now > counted) at += testScheduler.currentTime
      counted = now
    }
    val waits = at.zipWithNext { a, b -> (b - a + 50) / 1000 }
    assertEquals(listOf(4L, 8L, 16L, 30L, 30L), waits.take(5))
    assertEquals("the first wait", 2L, (at.first() + 50) / 1000)
    core.close()
  }

  @Test
  fun `a failed availability is an error to retry, and the results still come`() = runTest {
    val server = Fake().apply { failAvailability = true }
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), today = { day })
    advanceUntilIdle()
    assertTrue(core.options.value.error != null)
    assertTrue(SearchDimension.entries.all(core.options.value::hasFailed))
    assertEquals(2, core.results.value.total)
    server.failAvailability = false
    core.retry()
    advanceUntilIdle()
    assertNull(core.options.value.error)
    assertTrue(core.options.value.isSettled)
    core.close()
  }

  @Test
  fun `a query is answered by smart search, stock Immich by metadata, with no options asked`() = runTest {
    val server = Fake()
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), SearchState().submit("dog"), today = { day })
    advanceUntilIdle()
    assertEquals(ResultsSource.Smart, core.results.value.source)
    core.close()
    val stock = Fake().apply { capabilities = SearchCapabilities.Stock }
    val plain = SearchCore(SearchScope.Photos(), stock, CoroutineScope(StandardTestDispatcher(testScheduler)), today = { day })
    advanceUntilIdle()
    assertEquals(ResultsSource.Metadata, plain.results.value.source)
    assertFalse(plain.options.value.facetsSupported)
    assertTrue(stock.asked.none { it.startsWith("options") })
    assertEquals(Options.Unsupported.copy(forState = SearchState()), plain.options.first())
    plain.close()
  }
}
