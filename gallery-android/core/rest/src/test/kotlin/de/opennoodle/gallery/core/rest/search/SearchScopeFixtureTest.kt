package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/search_scope`: the iOS build's `SearchMovesTests`, the people translation and the scope stack. */
@RunWith(Parameterized::class)
class SearchScopeFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = SearchScopeRunner.check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("search_scope")
  }
}

/** Maps a `search_scope` step onto the Kotlin code; the formats are `fixtures/README.md`'s ("Search scopes"). */
object SearchScopeRunner : SuiteRunner {
  override val suite = "search_scope"
  override val functions = setOf("moved", "filtersMoved", "session")

  /** The one anchor the cases name, `a`, where a grid stood. */
  private val anchorA = SearchAnchor(0, 11, 0, 240)

  private fun scope(text: String): SearchScope {
    val parts = text.split(':')
    return when (parts[0]) {
      "photos" -> SearchScope.Photos()
      "album" -> SearchScope.Album(parts[1])
      "spaceAlbum" -> SearchScope.SpaceAlbum(parts[1])
      "space" -> SearchScope.Space(parts[1])
      "person" -> SearchScope.PersonalPerson(parts[1])
      "spacePerson" -> SearchScope.SpacePerson(parts[1], parts[2])
      "place" -> SearchScope.Place(parts[1])
      "favorites" -> SearchScope.Favorites
      "archive" -> SearchScope.Archive("me")
      "videos" -> SearchScope.Videos
      "recentlyAdded" -> SearchScope.RecentlyAdded("me")
      "recentlyTaken" -> SearchScope.RecentlyTaken("me")
      else -> error("no scope '$text'")
    }
  }

  private fun name(scope: SearchScope): String = when (scope) {
    is SearchScope.Photos -> "photos"
    is SearchScope.Album -> "album:${scope.album}"
    is SearchScope.SpaceAlbum -> "spaceAlbum:${scope.album}"
    is SearchScope.Space -> "space:${scope.space}"
    is SearchScope.PersonalPerson -> "person:${scope.person}"
    is SearchScope.SpacePerson -> "spacePerson:${scope.space}:${scope.person}"
    is SearchScope.Place -> "place:${scope.city}"
    is SearchScope.Tag -> "tag:${scope.path}"
    SearchScope.Favorites -> "favorites"
    is SearchScope.Archive -> "archive"
    SearchScope.Videos -> "videos"
    is SearchScope.RecentlyAdded -> "recentlyAdded"
    is SearchScope.RecentlyTaken -> "recentlyTaken"
  }

  /** `[filterId, name, profile id, person or spacePerson, space]`, the last three when known. */
  private fun person(e: JsonElement): PersonPick {
    val a = e.jsonArray
    val kind = a.getOrNull(3)?.text()
    return PersonPick(a[0].text(), a[1].text(), a.getOrNull(2)?.text(), kind?.let { if (it == "spacePerson") "space-person" else "user-person" }, a.getOrNull(4)?.text())
  }

  private fun spaces(e: JsonElement?) = SearchSpaces(e?.jsonObject?.get("timeline")?.jsonArray?.map { it.text() }?.toSet())

  private fun place(e: JsonElement?): Tab = when (e?.text()) {
    null, "photos" -> Tab.Photos
    "spaces" -> Tab.Spaces
    "albums" -> Tab.Albums
    else -> error("no place '$e'")
  }

  private fun placeName(tab: Tab) = tab.name.lowercase()

  /** A page's id: the tab's first page at depth 0, else one per depth. */
  private fun page(tab: Tab, depth: Int) = if (depth == 0) Page.rootOf(tab) else 100 + depth

  private fun anchor(e: JsonElement?) = when (e?.textOrNull()) {
    null -> null
    "a" -> anchorA
    else -> error("no anchor '$e'")
  }

  private fun filters(o: JsonObject): Filters {
    var f = Filters(people = o["people"]?.jsonArray?.map(::person).orEmpty())
    o["place"]?.jsonArray?.let { f = f.copy(place = PlacePick(it[0].text(), city = it.getOrNull(1)?.text())) }
    o["album"]?.let { f = f.copy(album = album(it.text())) }
    o["minRating"]?.let { f = f.copy(minRating = it.jsonPrimitive.intOrNull) }
    o["favorites"]?.let { f = f.favorites(favorites(it)) }
    return f
  }

  private fun favorites(e: JsonElement) = FavoritesFilter.entries.first { it.name.lowercase() == e.text() }

  private fun album(text: String) = when (text) {
    "inAlbum" -> AlbumFilter.InAlbum
    "notInAlbum" -> AlbumFilter.NotInAlbum
    else -> AlbumFilter.Any
  }

  private fun render(f: Filters): JsonObject = buildJsonObject {
    if (f.people.isNotEmpty()) put("people", strings(f.people.map { it.filterId }))
    f.place?.let { put("place", strings(listOfNotNull(it.country, it.city))) }
    when (f.album) {
      AlbumFilter.InAlbum -> put("album", "inAlbum")
      AlbumFilter.NotInAlbum -> put("album", "notInAlbum")
      AlbumFilter.Any -> Unit
    }
    f.minRating?.let { put("minRating", it) }
    f.date?.let { put("date", TypingRender.date(it)) }
    if (f.favorites != FavoritesFilter.All) put("favorites", f.favorites.name.lowercase())
    if (f.archivedOnly) put("archivedOnly", true)
    if (f.media != MediaFilter.All) put("media", f.media.name.lowercase())
  }

  private fun edit(f: Filters, o: JsonObject): Filters {
    var now = f
    o["addPerson"]?.let { now = now.copy(people = now.people + person(it)) }
    if ("minRating" in o) now = now.copy(minRating = o.getValue("minRating").jsonPrimitive.intOrNull)
    o["favorites"]?.let { now = now.favorites(favorites(it)) }
    o["archivedOnly"]?.let { now = now.archivedOnly(it.jsonPrimitive.boolean) }
    o["date"]?.let { d ->
      val (kind, value) = d.text().split(' ')
      now = now.copy(date = when (kind) {
        "year" -> DateFilter.Year(value.toInt())
        else -> error("no date '$d'")
      })
    }
    return now
  }

  private fun view(s: SearchStack): JsonObject = buildJsonObject {
    put("place", placeName(s.tab))
    put("depth", s.depth)
    put("scope", name(s.scope))
    put("anchor", if (s.anchor == null) JsonNull else JsonPrimitive(if (s.anchor == anchorA) "a" else "?"))
    put("backStop", s.backStop?.let { JsonPrimitive(name(it.scope)) } ?: JsonNull)
    put("trail", strings(s.trail.map { name(it.scope) }))
    put("filters", render(s.state.filters))
  }

  private fun dropped(move: SearchMove): JsonObject = buildJsonObject { put("dropped", render(move.dropped)) }

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "moved" -> {
      val from = input["from"]?.textOrNull()?.let(::scope)
      val moved = person(input.getValue("person")).moved(from, scope(input.getValue("to").text()), input["isQuery"]?.jsonPrimitive?.boolean == true, spaces(input["spaces"]))
      buildJsonObject { put("filterId", moved?.filterId?.let(::JsonPrimitive) ?: JsonNull) }
    }
    "filtersMoved" -> {
      val moved = filters(input.getValue("filters").jsonObject)
        .moved(scope(input.getValue("from").text()), scope(input.getValue("to").text()), input["isQuery"]?.jsonPrimitive?.boolean == true, spaces(input["spaces"]))
      buildJsonObject {
        put("kept", render(moved.kept))
        put("dropped", render(moved.dropped))
      }
    }
    "session" -> session(input)
    else -> error("no function $fn")
  }

  private fun session(input: JsonObject): JsonElement {
    val start = input.getValue("start").jsonObject
    val spaces = spaces(input["spaces"])
    val tab = place(start["place"])
    val depth = start["depth"]?.jsonPrimitive?.int ?: 0
    var s = SearchStack(
      tab, depth, page(tab, depth), scope(start.getValue("scope").text()), SearchState(filters(start["filters"]?.jsonObject ?: JsonObject(emptyMap()))),
      anchor(start["anchor"]),
    )
    val results = input.getValue("ops").jsonArray.map { op ->
      val o = op.jsonObject
      when {
        "move" in o -> {
          val to = place(o["place"])
          val d = o.getValue("depth").jsonPrimitive.int
          // A page of another tab's stack stands in for each page under the one the search leaves.
          val move = s.move(scope(o.getValue("move").text()), to, d, page(to, d), spaces)
          s = move.search
          dropped(move)
        }
        "back" in o -> s.back(spaces).also { s = it.search }.let(::dropped)
        "library" in o -> {
          val kept = if (s.tab == Tab.Photos) emptyList() else List(s.depth) { Page(100 + it + 1, Route.Settings) }
          s.library(scope(o.getValue("library").text()), Page.rootOf(Tab.Photos), anchor(o["anchor"]), spaces, kept).also { s = it.search }.let(::dropped)
        }
        "set" in o -> {
          s = s.copy(state = s.state.copy(filters = edit(s.state.filters, o.getValue("set").jsonObject)))
          JsonNull
        }
        "check" in o -> view(s)
        "stop" in o -> s.trail.last().let { stop ->
          buildJsonObject {
            put("place", placeName(stop.tab))
            put("depth", stop.depth)
            put("scope", name(stop.scope))
            put("anchor", if (stop.anchor == null) JsonNull else JsonPrimitive(if (stop.anchor == anchorA) "a" else "?"))
            put("dropped", render(stop.dropped))
          }
        }
        "roundTrip" in o -> buildJsonObject {
          put("same", SearchStack.of(s.toAt()) == s)
          put("trail", s.trail.size)
        }
        else -> error("no op $o")
      }
    }
    return buildJsonObject { put("results", JsonArray(results)) }
  }
}
