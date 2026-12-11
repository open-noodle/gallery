package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.SearchSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recent searches (iOS `SearchRecentsTests`; Android search spec 4.4, D10): ten for every page, per user, and the albums and spaces opened last. */
class SearchRecentsTest {
  private fun text(query: String) = SearchState().submit(query)

  private fun person(name: String) = SearchState().togglePerson(PersonPick("person:$name", name))

  @Test
  fun `only a search with something is recorded`() {
    var recents = SearchRecents().record(SearchState())
    assertTrue(recents.searches.isEmpty())
    recents = recents.record(person("Anna")).record(text("dogs"))
    assertEquals(listOf(Query.Text("dogs"), Query.None), recents.searches.map { it.query })
  }

  @Test
  fun `ten, newest first, without twins, and the order is not part of one`() {
    var recents = (0 until 12).fold(SearchRecents()) { r, n -> r.record(text("q$n")) }
    assertEquals(10, recents.searches.size)
    assertEquals(Query.Text("q11"), recents.searches.first().query)
    assertEquals(Query.Text("q2"), recents.searches.last().query)
    recents = recents.record(text("q5"))
    assertEquals(Query.Text("q5"), recents.searches.first().query)
    assertEquals(1, recents.searches.count { it.query == Query.Text("q5") })
    assertEquals(10, recents.record(text("q5").order(SearchOrder.Oldest)).searches.size)
  }

  @Test
  fun `a similar photo is not kept, nor the photos-only it brought`() {
    val similar = SearchState().similarTo("asset")
    assertTrue(SearchRecents().record(similar).searches.isEmpty())
    val kept = SearchRecents().record(similar.favoritesOnly(true)).searches.single()
    assertEquals(Query.None, kept.query)
    assertEquals(MediaFilter.All, kept.filters.media)
    assertTrue(kept.filters.favoritesOnly)
  }

  @Test
  fun `recorded when the search ends or moves, not while it changes on its page`() {
    val library = SearchScope.Photos()
    var recents = SearchRecents().follow(library, text("cats"), library)
    assertTrue(recents.searches.isEmpty())
    recents = recents.follow(library, text("cats"), SearchScope.Album("a"))
    assertEquals(listOf(Query.Text("cats")), recents.searches.map { it.query })
    recents = recents.follow(SearchScope.Album("a"), text("cats"), null)
    assertEquals(listOf(Query.Text("cats")), recents.searches.map { it.query })
  }

  @Test
  fun `clear and forget`() {
    val recents = SearchRecents().record(text("dogs")).record(text("cats")).opened(SearchScope.Album("a"))
    assertEquals(listOf("cats", "dogs"), recents.texts)
    assertEquals(listOf("cats"), recents.forget("dogs").texts)
    assertTrue(recents.clear().searches.isEmpty())
    assertEquals(1, recents.clear().opened.size)
  }

  @Test
  fun `albums, spaces and space albums opened, newest first, each once whatever its name`() {
    val a = SearchScope.Album("a")
    val b = SearchScope.Space("b")
    var recents = SearchRecents().opened(a).opened(b).opened(SearchScope.Album("a", "Trip")).opened(SearchScope.Favorites).opened(SearchScope.Photos())
    assertEquals(listOf(SearchScope.Album("a", "Trip"), b), recents.opened)
    recents = (0 until 20).fold(recents) { r, n -> r.opened(SearchScope.SpaceAlbum("s$n")) }
    assertEquals(SearchRecents.MOST_OPENED, recents.opened.size)
  }

  @Test
  fun `kept as JSON and read back, item by item`() {
    val recents = SearchRecents().record(person("Anna")).record(text("dogs")).opened(SearchScope.Album("a", "Trip"))
    val json = recents.toJson()
    assertEquals(recents, SearchRecents.read(json))
    assertEquals(recents, SearchRecents.read(Json.parseToJsonElement(json.toString())))
    assertEquals(SearchRecents(), SearchRecents.read(null))
    assertEquals(SearchRecents(), SearchRecents.read(JsonPrimitive("not json")))
    // One this version cannot read is left out, never the whole list; one with nothing left is no search at all.
    val later = Json.parseToJsonElement(
      """{"searches":[{"query":{"type":"rocket"}},${Json.encodeToString(SearchRecent.serializer(), SearchRecent(Filters(favoritesOnly = true)))},{"filters":{}}],"opened":[{"type":"rocket"}],"newKey":1}""",
    )
    val read = SearchRecents.read(later)
    assertEquals(listOf(SearchRecent(Filters(favoritesOnly = true))), read.searches)
    assertTrue(read.opened.isEmpty())
  }

  @Test
  fun `an earlier version's texts read as searches of those texts alone`() {
    val old = JsonArray(listOf("red car", " ", "dogs", "red car").map(::JsonPrimitive))
    assertEquals(listOf("red car", "dogs"), SearchRecents.read(old).texts)
    assertTrue(SearchRecents.read(old).searches.all { it.filters == Filters() })
  }

  @Test
  fun `per user in the settings, and an earlier version's settings file still reads`() {
    val settings = SearchSettings().withRecents("me", SearchRecents().record(text("dogs")))
    assertEquals(listOf("dogs"), settings.recentsOf("me").texts)
    assertTrue(settings.recentsOf("you").searches.isEmpty())
    assertTrue(settings.recentsOf(null).searches.isEmpty())
    val json = Json { ignoreUnknownKeys = true }
    val earlier = json.decodeFromString(
      SearchSettings.serializer(),
      """{"folded":["People"],"hidden":["Tags"],"peopleByName":true,"pane":false,"recent":{"me":["red car","cats"]}}""",
    )
    assertEquals(listOf("red car", "cats"), earlier.recentsOf("me").texts)
    assertEquals(setOf("Tags"), earlier.oldHidden)
    assertTrue(earlier.peopleByName)
    val again = json.decodeFromString(SearchSettings.serializer(), json.encodeToString(SearchSettings.serializer(), earlier.migrated()))
    assertEquals(listOf(SearchWidgetId.Tags), SearchLayout.read(again.searchLayout).hiddenIds { true })
    assertEquals(listOf("red car", "cats"), again.recentsOf("me").texts)
  }
}
