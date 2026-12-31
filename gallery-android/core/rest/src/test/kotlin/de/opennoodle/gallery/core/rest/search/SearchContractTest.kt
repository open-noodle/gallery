package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.rest.patient
import de.opennoodle.gallery.testing.ContractServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

private val dir = File(System.getProperty("gallery.contracts.dir"), "search_contract")

/** What each fake UUID of the recordings stands for, from every file's legend. */
private val ids: Map<String, String> by lazy {
  dir.listFiles { f -> f.extension == "json" }!!.flatMap { file ->
    (Json.parseToJsonElement(file.readText()).jsonObject["ids"] as? JsonObject).orEmpty().map { (uuid, label) -> label.jsonPrimitive.content to uuid }
  }.toMap()
}

private fun id(label: String) = ids[label] ?: error("no fixture names $label")

private fun body(name: String): JsonElement = Json.parseToJsonElement(File(dir, "$name.json").readText()).jsonObject.getValue("response").jsonObject.getValue("body")

private fun JsonElement.o(name: String) = jsonObject.getValue(name)

private fun JsonElement.list(name: String) = jsonObject.getValue(name).jsonArray

private fun JsonElement.str(name: String) = jsonObject.getValue(name).jsonPrimitive.content

private fun JsonElement.num(name: String) = jsonObject[name]?.jsonPrimitive?.intOrNull

/** One screen's search as a person uses it, as `search_core_contract_test.dart` walks it: open, two filters, the results. */
class Flow(
  val name: String,
  val scope: () -> SearchScope,
  val unfiltered: String = "scope-$name",
  val initial: SearchState = SearchState(),
  val query: Boolean = false,
  val filter: (SearchState, Options) -> SearchState,
) {
  override fun toString() = name
}

private fun Options.person(name: String) = people!!.first { it.name == name }.let { PersonPick(it.filterId, it.name, it.profileId, it.profileType, it.profileSpaceId) }

private fun Options.tag(value: String) = tags!!.first { it.value == value }.let { TagPick(it.id, it.value) }

/**
 * The search engine against the recorded server (`mobile/test/fixtures/search_contract`), which answers only what a real server was
 * recorded answering: options, counts and results must be the recorded ones, and any request no recording holds (a stray
 * `withSharedSpaces` on an album, say) fails.
 */
@RunWith(Parameterized::class)
class SearchContractTest(private val flow: Flow) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun flows() = listOf(
      Flow("photos", { SearchScope.Photos() }, unfiltered = "dimension-photos") { s, _ -> s.place(PlacePick("Japan", city = "Kyoto")).minRating(3) },
      Flow("album", { SearchScope.Album(id("album:trip")) }) { s, _ -> s.media(MediaFilter.Photos).place(PlacePick("Japan")) },
      Flow("space-album", { SearchScope.SpaceAlbum(id("album:space-trip")) }) { s, _ -> s.place(PlacePick("Spain", city = "Madrid")).media(MediaFilter.Photos) },
      Flow("space", { SearchScope.Space(id("space:family")) }) { s, o -> s.togglePerson(o.person("Pia")).place(PlacePick("Japan", city = "Kyoto")) },
      Flow("personal-person", { SearchScope.PersonalPerson(id("person:anna")) }) { s, o -> s.togglePerson(o.person("Ben")).place(PlacePick("Japan")) },
      Flow("space-person", { SearchScope.SpacePerson(id("space:family"), id("space-person:pia")) }) { s, _ -> s.camera(CameraPick("Sony", "A7 IV")).media(MediaFilter.Photos) },
      Flow("place", { SearchScope.Place("Lisbon") }) { s, o -> s.togglePerson(o.person("Anna")).camera(CameraPick("Apple")) },
      Flow("favorites", { SearchScope.Favorites }) { s, o -> s.togglePerson(o.person("Anna")).place(PlacePick("Portugal")) },
      Flow("archive", { SearchScope.Archive(id("user:me")) }) { s, _ -> s.place(PlacePick("Japan", city = "Osaka")).media(MediaFilter.Photos) },
      Flow("videos", { SearchScope.Videos }) { s, _ -> s.place(PlacePick("Germany")).date(DateFilter.Year(2024)) },
      Flow("recently-added", { SearchScope.RecentlyAdded(id("user:me")) }) { s, o -> s.toggleTag(o.tag("beach")).minRating(5) },
      Flow("recently-taken", { SearchScope.RecentlyTaken(id("user:me")) }) { s, _ -> s.text(TextFilters(ocr = "menu", fileName = "menu")) },
      Flow("similar", { SearchScope.Photos() }, initial = SearchState().similarTo(id("asset:kyoto-1")), query = true) { s, _ ->
        s.place(PlacePick("Japan", city = "Kyoto")).camera(CameraPick("Fujifilm"))
      },
    )
  }

  @Test
  fun `options, two filters, results`() = runBlocking {
    val server = ContractServer.search { !it.startsWith("older-") && !it.startsWith("stock-") }
    server.start()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val core = SearchCore(flow.scope(), LiveSearchServer(transport(server)), scope, flow.initial, today, ZoneOffset.UTC, instant)

      val opened = core.optionsSettled()
      assertOptions(opened, flow.unfiltered)
      if (flow.initial.isEmpty) assertEquals("the whole scope is remembered", opened.availability, core.scopeAvailability.value)
      val first = server.dispatcher.served
      assertTrue("availability comes before the lists", first.indexOf("${flow.unfiltered}-availability") < first.indexOf("${flow.unfiltered}-people"))

      core.update { flow.filter(it, opened) }
      assertOptions(core.optionsSettled(), "scope-${flow.name}-filtered", before = opened)

      val results = withTimeout(10_000) { core.results.first { !it.loading && it.forState == core.state.value } }
      assertNull(results.error)
      val total = body("scope-${flow.name}-filtered-total").num("total")
      if (flow.query) {
        assertEquals(ResultsSource.Smart, results.source)
        val smart = body("scope-${flow.name}-filtered-smart")
        assertEquals(smart.o("assets").list("items").map { it.str("id") }, results.hits!!.map { it.id })
      } else {
        assertEquals(ResultsSource.Timeline, results.source)
        val buckets = body("scope-${flow.name}-filtered-timeline-buckets").jsonArray
        assertEquals(buckets.map { it.str("timeBucket") to it.num("count") }, results.buckets!!.map { it.month to it.count })
        assertEquals("results and options agree", total, results.total)
        val month = core.bucket(results.buckets.first().month, results)
        assertEquals(body("scope-${flow.name}-filtered-timeline-bucket").list("id").map { it.jsonPrimitive.content }, month.map { it.id })
        assertEquals(results.buckets.first().count, month.size)
      }
      assertEquals(emptyList<String>(), server.dispatcher.unmatched)
      core.close()
    } catch (e: Throwable) {
      throw AssertionError("unmatched: ${server.dispatcher.unmatched}", e)
    } finally {
      scope.cancel()
      server.stop()
    }
  }

  private suspend fun SearchCore.optionsSettled(): Options = withTimeout(10_000) {
    options.first { o -> o.forState == state.value && o.isSettled && o.failed.isEmpty() }
  }

  /** The lists are the answer's; after its people and tags come those of [before] it lacks, with nothing. */
  private fun assertOptions(options: Options, prefix: String, before: Options? = null) {
    val a = body("$prefix-availability").o("availability").jsonObject
    val o = options.availability!!
    assertEquals(
      "$prefix availability",
      a.mapValues { it.value.jsonPrimitive.booleanOrNull },
      mapOf(
        "hasAssets" to o.hasAssets, "hasAssetsInAlbum" to o.hasAssetsInAlbum, "hasAssetsNotInAlbum" to o.hasAssetsNotInAlbum,
        "hasCameras" to o.hasCameras, "hasFavorites" to o.hasFavorites, "hasImages" to o.hasImages, "hasPeople" to o.hasPeople,
        "hasPlaces" to o.hasPlaces, "hasRatings" to o.hasRatings, "hasTags" to o.hasTags, "hasVideos" to o.hasVideos,
        "hasSharedFavorites" to o.hasSharedFavorites,
      ),
    )
    assertEquals("$prefix total", body("$prefix-total").num("total"), options.total)
    val people = body("$prefix-people").list("people")
    val tags = body("$prefix-tags").list("tags")
    fun leftOut(ids: List<String>, answered: List<JsonElement>, id: String) = (ids - answered.map { it.str(id) }.toSet()).map { it to 0 }
    assertEquals("$prefix people left out", leftOut(before?.people.orEmpty().map { it.filterId }, people, "filterId"), options.people!!.drop(people.size).map { it.filterId to it.count })
    assertEquals("$prefix tags left out", leftOut(before?.tags.orEmpty().map { it.id }, tags, "id"), options.tags!!.drop(tags.size).map { it.id to it.count })
    assertEquals(
      "$prefix people",
      people.map { listOf(it.str("filterId"), it.str("name"), it.num("count"), it.jsonObject["isSelected"]?.jsonPrimitive?.booleanOrNull, it.jsonObject["isPet"]?.jsonPrimitive?.booleanOrNull) },
      options.people.take(people.size).map { listOf(it.filterId, it.name, it.count, it.isSelected, it.isPet) },
    )
    assertEquals("$prefix tags", tags.map { listOf(it.str("id"), it.str("value"), it.num("count")) }, options.tags.take(tags.size).map { listOf(it.id, it.value, it.count) })
    assertEquals(
      "$prefix places",
      body("$prefix-places").list("countries").map { c -> listOf(c.str("country"), c.num("count"), c.list("cities").map { listOf(it.str("city"), it.num("count")) }) },
      options.countries!!.map { c -> listOf(c.country, c.count, c.cities!!.map { listOf(it.city, it.count) }) },
    )
    assertEquals(
      "$prefix cameras",
      body("$prefix-cameras").list("cameraMakes").map { m -> listOf(m.str("make"), m.num("count"), m.list("models").map { listOf(it.str("model"), it.num("count")) }) },
      options.cameras!!.map { m -> listOf(m.make, m.count, m.models!!.map { listOf(it.model, it.count) }) },
    )
    assertEquals("$prefix ratings", body("$prefix-ratings").list("ratings").map { listOf(it.num("rating"), it.num("count")) }, options.ratings!!.map { listOf(it.rating, it.count) })
    assertEquals("$prefix media", body("$prefix-mediaTypes").list("mediaTypes").map { listOf(it.str("type"), it.num("count")) }, options.mediaTypes!!.map { listOf(it.type.wire, it.count) })
    assertEquals(
      "$prefix months",
      body("$prefix-time").list("timeBuckets").map { LocalDate.parse(it.str("timeBucket")).let { d -> listOf(d.year, d.monthValue, it.num("count")) } },
      options.months!!.map { listOf(it.year, it.month, it.count) },
    )
    assertFalse(options.stale)
    assertNull(options.error)
  }
}

internal val today = { LocalDate.of(2026, 10, 23) }
internal val instant = SearchTiming(options = 0, results = 0)

internal fun transport(server: ContractServer) = HttpTransport(OkHttpClient().patient(), { server.endpoint.toHttpUrl() })

/** The two servers this stack is not: an older Gallery and stock Immich. */
class SearchOtherServersTest {
  @Test
  fun `an older Gallery has lists without counts, cities per country, and months from the timeline`() = runBlocking {
    val server = ContractServer.search { name ->
      // older-favorites-* is a newer server than older-*: it has searchOptions.
      (name.startsWith("older-") && !name.startsWith("older-favorites-")) || name.startsWith("scope-photos-filtered-timeline") || name == "timeline-buckets-photos"
    }
    server.start()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val core = SearchCore(SearchScope.Photos(), LiveSearchServer(transport(server)), scope, today = today, zone = ZoneOffset.UTC, timing = instant)
      var options = withTimeout(10_000) { core.options.first { o -> o.countries?.all { it.cities != null } == true && o.months != null && !o.hasCounts } }
      val suggestions = body("older-filters-photos")
      assertEquals(suggestions.list("countries").map { it.jsonPrimitive.content }, options.countries!!.map { it.country })
      assertTrue(options.countries.all { it.count == null })
      assertEquals(body("older-cities-photos-japan").jsonArray.map { it.jsonPrimitive.content }, options.countries.first { it.country == "Japan" }.cities!!.map { it.city })
      assertEquals(suggestions.list("people").map { "person:" + it.o("primaryProfile").str("id") }, options.people!!.map { it.filterId })
      assertTrue(options.people.all { it.count == null })
      assertEquals(body("timeline-buckets-photos").jsonArray.map { it.str("timeBucket").take(7) }, options.months!!.map { "%04d-%02d".format(it.year, it.month) })

      core.update { it.place(PlacePick("Japan", city = "Kyoto")).minRating(3) }
      options = withTimeout(10_000) { core.options.first { o -> o.countries?.map { it.country } == body("older-filters-photos-kyoto").list("countries").map { it.jsonPrimitive.content } && o.countries.all { it.cities != null } } }
      assertEquals(listOf("Kyoto"), options.countries!!.first { it.country == "Japan" }.cities!!.map { it.city })

      val results = withTimeout(10_000) { core.results.first { !it.loading && it.forState == core.state.value } }
      assertEquals(body("scope-photos-filtered-total").num("total"), results.total)
      assertTrue(server.dispatcher.requests.none { it.endsWith("/search/options") })
      assertEquals(emptyList<String>(), server.dispatcher.unmatched)
    } catch (e: Throwable) {
      throw AssertionError("unmatched: ${server.dispatcher.unmatched}", e)
    } finally {
      scope.cancel()
      server.stop()
    }
  }

  @Test
  fun `stock Immich has no facets, and browses through metadata search with its statistics`() = runBlocking {
    val server = ContractServer.search { it.startsWith("stock-") }
    server.start()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val core = SearchCore(SearchScope.Photos(), LiveSearchServer(transport(server)), scope, today = today, zone = ZoneOffset.UTC, timing = instant)
      assertFalse(withTimeout(10_000) { core.options.first { !it.facetsSupported } }.facetsSupported)
      core.update { it.media(MediaFilter.Photos).favoritesOnly(true) }
      val results = withTimeout(10_000) { core.results.first { !it.loading && it.forState == core.state.value } }
      assertEquals(ResultsSource.Metadata, results.source)
      assertEquals(body("stock-search-statistics-photos").num("total"), results.total)
      assertEquals(body("stock-search-metadata-photos").o("assets").list("items").map { it.str("id") }, results.hits!!.map { it.id })
      assertEquals(
        setOf("GET /api/server/version", "GET /api/server/features", "POST /api/search/metadata", "POST /api/search/statistics"),
        server.dispatcher.requests.toSet(),
      )
      assertEquals(emptyList<String>(), server.dispatcher.unmatched)
    } finally {
      scope.cancel()
      server.stop()
    }
  }
}

private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

@Suppress("unused")
private fun JsonElement.array(): JsonArray = jsonArray
