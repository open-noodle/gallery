package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceMember
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** List search on the four lists (iOS `AlbumsListSearchTests`, `PeopleListSearchTests`, `ListSearchTests`). */
class ListListsTest {
  private fun id(n: Long) = RemoteId(0x51, n)
  private fun user(n: Long, name: String) = CollectionUser(id(n), name, "$name@test.local", "blue", false, 0)

  private val me = user(90, "Maria")
  private val anna = user(91, "Anna")
  private val ben = user(92, "Ben")

  private fun album(n: Long, name: String, owner: CollectionUser? = me, description: String = "") = Album(
    id(n), name, description, 0, 0, null, false, AlbumOrder.NewestFirst, 1, null, null, owner, if (owner == me) AlbumRole.Owner else AlbumRole.Editor, false,
  )

  private fun space(n: Long, name: String, vararg members: CollectionUser, role: SpaceRole = SpaceRole.Owner) = Space(
    id(n), name, null, null, me.id, null, null, false, false, null, 0, 0, members.map { SpaceMember(it, SpaceRole.Viewer, 0, true) }, 1, 0, emptyList(), role, true,
  )

  // Albums: sorted by newest photo, as the list is.
  private val albums = listOf(album(1, "Summer 2024"), album(2, "Lisbon", anna), album(3, "Summer in Portugal"), album(4, "Kyoto trip", description = "Temples"))

  @Test
  fun `typing filters the albums in the list's own sort`() {
    assertEquals(listOf("Summer 2024", "Summer in Portugal"), searchAlbums(albums, ListQuery("sumer")).map { it.name })
    assertEquals(listOf("Summer in Portugal", "Summer 2024"), searchAlbums(albums.reversed(), ListQuery("sumer")).map { it.name }.filter { it.startsWith("Summer") })
    assertEquals("by its description too", listOf("Kyoto trip"), searchAlbums(albums, ListQuery("temples")).map { it.name })
    assertEquals(listOf("Kyoto trip"), searchAlbums(albums, ListQuery("kyto")).map { it.name })
    assertEquals("nothing typed: all of them", albums, searchAlbums(albums, ListQuery()))
  }

  @Test
  fun `an owner's token keeps their albums, any of the chosen owners, and the at text names no album`() {
    val owners = albumOwners(albums)
    assertEquals(listOf("Anna" to 1, "Maria" to 3), owners.map { it.name to it.count })
    assertEquals("what follows @ is not an album's name", 4, searchAlbums(albums, ListQuery("@an")).size)
    val anna = ListQuery("@an").add(owners[0])
    assertEquals("", anna.text)
    assertEquals(listOf("Lisbon"), searchAlbums(albums, anna).map { it.name })
    assertEquals("any of them", 4, searchAlbums(albums, anna.add(owners[1])).size)
    assertEquals(listOf("Lisbon"), searchAlbums(albums, ListQuery("lisbn", listOf(ListToken("${this.anna.id}", "Anna")))).map { it.name })
  }

  @Test
  fun `an album whose owner is not synced is left out once an owner is chosen`() {
    val unsynced = albums + album(5, "Somebody's", owner = null)
    assertEquals(5, searchAlbums(unsynced, ListQuery()).size)
    assertEquals("not offered", listOf("Anna", "Maria"), albumOwners(unsynced).map { it.name })
    assertFalse(searchAlbums(unsynced, ListQuery(tokens = listOf(ListToken("${me.id}", "Maria")))).any { it.owner == null })
  }

  @Test
  fun `a space must have every member chosen, the viewer is never offered, and the filter row narrows it`() {
    val spaces = listOf(
      space(1, "Family", me, anna, ben), space(2, "Climbing", me, anna, role = SpaceRole.Editor), space(3, "Book club", me, ben), space(4, "Work", me),
    )
    assertEquals(listOf("Anna" to 2, "Ben" to 2), spaceMembers(spaces, me.id).map { it.name to it.count })
    val both = ListQuery(tokens = listOf(ListToken("${anna.id}", "Anna"), ListToken("${ben.id}", "Ben")))
    assertEquals("every one of them", listOf("Family"), searchSpaces(spaces, both).map { it.name })
    assertEquals(listOf("Family", "Climbing"), searchSpaces(spaces, ListQuery(tokens = both.tokens.take(1))).map { it.name })
    assertEquals(listOf("Family", "Book club", "Work"), searchSpaces(spaces, ListQuery(), SpaceFilter.Mine).map { it.name })
    assertEquals(listOf("Climbing"), searchSpaces(spaces, ListQuery(), SpaceFilter.SharedWithMe).map { it.name })
    assertEquals("by name, fuzzily", listOf("Climbing"), searchSpaces(spaces, ListQuery("climbng")).map { it.name })
  }

  @Test
  fun `people match by name, accents or a typo left out, in the page's order, the unnamed only while nothing is typed`() {
    val people = listOf("Zoë" to 40, "" to 30, "Łukasz" to 20, "Anna" to 10, "Annabel" to 50).mapIndexed { i, (name, photos) ->
      Person(PersonRef(id(i.toLong())), name, photos = photos)
    }.sortedByDescending { it.photos }
    assertEquals(5, peopleMatching(people, "").size)
    assertEquals(listOf("Zoë"), peopleMatching(people, "zoe").map { it.name })
    assertEquals(listOf("Łukasz"), peopleMatching(people, "lukas").map { it.name })
    assertEquals("the most photos first, as the page sorts", listOf("Annabel", "Anna"), peopleMatching(people, "anna").map { it.name })
    assertEquals("one typo", listOf("Zoë"), peopleMatching(people, "zoee").map { it.name })
    assertTrue(peopleMatching(people, "zzz").isEmpty())
  }

  @Test
  fun `a city is found by its own name or its country's, in the list's order`() {
    val cover = AssetDetails(
      AssetRef(RowKey(0, 1), id(1), null), id(1), AssetKind.Image, "a.jpg", 0, 0, 1, 1, null, false, false, null, false, false, AssetVisibility.Timeline, null, null,
      null, null, null, null, 0,
    )
    fun place(city: String, country: String? = null) = Place(city, 1, cover, null, country)
    val all = listOf(place("Kyoto", "Japan"), place("Lisbon", "Portugal"), place("Porto", "Portugal"), place("Zürich"))
    assertEquals(listOf("Lisbon", "Porto"), placesMatching(all, "portugal").map { it.city })
    assertEquals(listOf("Kyoto"), placesMatching(all, "kyto").map { it.city })
    assertEquals(listOf("Zürich"), placesMatching(all, "zurich").map { it.city })
    assertEquals(4, placesMatching(all, "").size)
    val hungarian = Locale.forLanguageTag("hu")
    val abroad = listOf(place("Berlin", "Germany"), place("Kyoto", "Japan"))
    assertEquals("the country as the reader calls it", listOf("Berlin"), placesMatching(abroad, "németország", hungarian).map { it.city })
    assertEquals("and as it is stored", listOf("Berlin"), placesMatching(abroad, "germany", hungarian).map { it.city })
    assertEquals(emptyList<String>(), placesMatching(abroad, "németország").map { it.city })
  }

  @Test
  fun `the map finds the cities and countries of its photos, and keeps those taken there`() {
    fun photos(vararg at: Pair<String?, String?>) = MapMarkers(
      at.size, LongArray(at.size) { it + 1L }, DoubleArray(at.size), DoubleArray(at.size), BooleanArray(at.size), Array(at.size) { at[it].first }, Array(at.size) { at[it].second },
    )
    val all = photos("Lisbon" to "Portugal", "Porto" to "Portugal", "Kyoto" to "Japan", null to null, null to "Japan")
    fun rows(typed: String) = markersIn(all, mapPlacesMatching(all, typed)).let { found -> List(found.size) { found.row(it).low } }
    assertNull("nothing typed", mapPlacesMatching(all, "  "))
    assertEquals("those without a place too", listOf(1L, 2L, 3L, 4L, 5L), rows(""))
    assertEquals(setOf("Portugal"), mapPlacesMatching(all, "portugl"))
    assertEquals(listOf(1L, 2L), rows("portugl"))
    assertEquals("a country without its city", listOf(3L, 5L), rows("japan"))
    assertEquals(listOf(3L), rows("kyto"))
    assertEquals("no place is not the same as nothing typed", emptySet<String>(), mapPlacesMatching(all, "dog"))
    assertEquals(emptyList<Long>(), rows("dog"))
    val abroad = photos("Berlin" to "Germany", "Turkey" to "United States")
    val hungarian = Locale.forLanguageTag("hu")
    assertEquals("by the reader's name, told by the stored one", setOf("Germany"), mapPlacesMatching(abroad, "németország", hungarian))
    assertEquals(setOf("Germany"), mapPlacesMatching(abroad, "germany", hungarian))
    assertEquals("a city is no country of the same name", emptySet<String>(), mapPlacesMatching(abroad, "törökország", hungarian))
    assertEquals(listOf("Lisbon", "Porto"), markersIn(all, setOf("Portugal")).let { found -> List(found.size) { found.city(it) } })
  }

  @Test
  fun `one list search at a time, from nothing each time, and the keyboard asked for once`() {
    val search = ListSearch()
    assertNull(search.open.value)
    search.set(ListQuery("x"))
    assertNull("nothing while none is open", search.open.value)
    search.follow(SearchedList.Albums)
    assertTrue(search.firstShow())
    assertFalse("once: an item closed again brings the list back without the keyboard", search.firstShow())
    search.set(ListQuery("kyto"))
    search.follow(SearchedList.Albums)
    assertEquals("the same list keeps what is typed", "kyto", search.of(SearchedList.Albums)?.query?.text)
    assertNull(search.of(SearchedList.Spaces))
    search.follow(SearchedList.People("s1"))
    assertEquals(ListQuery(), search.of(SearchedList.People("s1"))?.query)
    assertNull("another space's people are another list", search.of(SearchedList.People()))
    assertTrue(search.firstShow())
    search.clear()
    search.follow(null)
    assertNull(search.open.value)
  }
}
