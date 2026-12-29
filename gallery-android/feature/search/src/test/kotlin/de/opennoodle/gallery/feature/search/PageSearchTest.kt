package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.TypingModel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the dock's Search does on each page (iOS `PageSearch`). */
class PageSearchTest {
  private val a = RemoteId(0x11, 1)
  private val b = RemoteId(0x22, 2)
  private val me = "me"
  private val free = Policy()

  private fun scope(route: Route?, tab: Tab = Tab.Photos, view: LibraryView = LibraryView.Both) = PageSearch.scopeOf(route, tab, view, me)

  @Test
  fun `each page of table 1 searches its own photos`() {
    assertEquals(SearchScope.Photos(LibraryView.Personal), scope(null, view = LibraryView.Personal))
    assertEquals(SearchScope.Album("$a"), scope(Route.Album(a)))
    assertEquals(SearchScope.Space("$a"), scope(Route.Space(a)))
    assertEquals(SearchScope.SpaceAlbum("$b"), scope(Route.SpaceAlbum(a, b)))
    assertEquals(SearchScope.PersonalPerson("$a"), scope(Route.Person(a)))
    assertEquals("a space's person is searched in its space", SearchScope.SpacePerson("$b", "$a"), scope(Route.Person(a, b)))
    assertEquals(SearchScope.Place("Kyoto"), scope(Route.Place("Kyoto")))
    assertEquals(SearchScope.Favorites, scope(Route.Photos(PhotoList.Favorites)))
    assertEquals(SearchScope.Videos, scope(Route.Photos(PhotoList.Videos)))
    assertEquals(SearchScope.Archive(me), scope(Route.Photos(PhotoList.Archive)))
    assertEquals(SearchScope.RecentlyAdded(me), scope(Route.Photos(PhotoList.RecentlyAdded)))
    assertEquals(SearchScope.RecentlyTaken(me), scope(Route.Photos(PhotoList.RecentlyTaken)))
    assertEquals("a page put in the bar is the same page", SearchScope.Favorites, scope(null, Tab.Favorites))
  }

  @Test
  fun `pages without a scope, the lists and Trash have none`() {
    for (route in listOf(Route.Photos(PhotoList.Trash), Route.Settings, Route.Map(), Route.Memories, Route.People, Route.Places, Route.Collections, Route.LockedFolder, Route.SpaceMembers(a), Route.SpacePreferences(a))) {
      assertNull("$route", scope(route))
    }
    for (tab in listOf(Tab.Albums, Tab.Spaces, Tab.Library, Tab.People, Tab.Places, Tab.Map, Tab.Trash, Tab.Folders)) assertNull("$tab", scope(null, tab))
  }

  @Test
  fun `the four lists of table 2 search themselves where they are, and nothing else does`() {
    assertEquals(SearchedList.Albums, PageSearch.listOf(null, Tab.Albums))
    assertEquals(SearchedList.Spaces, PageSearch.listOf(null, Tab.Spaces))
    assertEquals(SearchedList.People(), PageSearch.listOf(Route.People, Tab.Library))
    assertEquals("a space's people", SearchedList.People("$a"), PageSearch.listOf(Route.SpacePeople(a), Tab.Spaces))
    assertEquals(SearchedList.Places, PageSearch.listOf(Route.Places, Tab.Library))
    assertEquals("a page put in the bar is the same page", SearchedList.People(), PageSearch.listOf(null, Tab.People))
    assertEquals(SearchedList.Places, PageSearch.listOf(null, Tab.Places))
    for (route in listOf(Route.Collections, Route.SpaceMembers(a), Route.SpacePreferences(a), Route.Album(a), Route.Memory(a), Route.Partner(a), Route.Photos(PhotoList.Trash))) {
      assertNull("$route", PageSearch.listOf(route, Tab.Library))
    }
    for (tab in listOf(Tab.Photos, Tab.Library, Tab.Favorites, Tab.Trash, Tab.Cleanup)) assertNull("$tab", PageSearch.listOf(null, tab))

    val albums = PageSearch.start(Navigation().select(Tab.Albums, free), free, LibraryView.Both, me)
    assertEquals(Tab.Albums to null, albums.tab to albums.search)
    assertEquals(SearchedList.Albums, PageSearch.listOf(albums))
    assertSame("tapped again it is the same search", albums, PageSearch.start(albums, free, LibraryView.Both, me))
    val people = PageSearch.start(Navigation(Tab.Spaces).push(Route.Space(a)).push(Route.SpacePeople(a)), free, LibraryView.Both, me)
    assertEquals(SearchedList.People("$a"), PageSearch.listOf(people))
    // An item opened from it: Search there is the item's own session, and the list's search waits under it.
    val covered = PageSearch.start(albums.push(Route.Album(a)), free, LibraryView.Both, me)
    assertEquals(SearchScope.Album("$a"), PageSearch.scopeOf(covered.search!!))
    assertEquals(SearchedList.Albums, PageSearch.listOf(covered))
    assertNull("not in read-only mode", PageSearch.start(Navigation(Tab.Albums), Policy(readOnly = true), LibraryView.Both, me).list)
  }

  /** The map among them: Search used to leave these pages for the Photos tab. */
  @Test
  fun `the map and the other pages of things with names are searched where they are, as a page and as a tab`() {
    for ((route, list) in listOf(
      Route.Map() to SearchedList.Map, Route.Map(GeoPoint(1.0, 2.0)) to SearchedList.Map, Route.Memories to SearchedList.Memories,
      Route.SharedLinks to SearchedList.SharedLinks, Route.Partners to SearchedList.Partners, Route.DeviceAlbums to SearchedList.DeviceAlbums,
      Route.SpaceAlbums(a) to SearchedList.SpaceAlbums("$a"), Route.SpaceAlbums(a, b) to SearchedList.SpaceAlbums("$a", "$b"),
      Route.Folder() to SearchedList.Folder(""), Route.Folder("data/a") to SearchedList.Folder("data/a"),
    )) {
      val on = Navigation(Tab.Library).push(route)
      val searched = PageSearch.start(on, free, LibraryView.Both, me)
      assertEquals("$route", list, PageSearch.listOf(searched))
      assertEquals("$route stays open", on.tab to on.pages, searched.tab to searched.pages)
      assertNull("$route opens no search of the Library", searched.search)
    }
    for ((tab, list) in listOf(
      Tab.Map to SearchedList.Map, Tab.Memories to SearchedList.Memories, Tab.SharedLinks to SearchedList.SharedLinks, Tab.Partners to SearchedList.Partners,
      Tab.Folders to SearchedList.Folder(""),
    )) {
      val searched = PageSearch.start(Navigation(tab), free, LibraryView.Both, me)
      assertEquals("$tab", tab, searched.tab)
      assertEquals("$tab", list, PageSearch.listOf(searched))
    }
  }

  @Test
  fun `what the map has no place for is searched in the Library, and ending that goes back to the map`() {
    val map = PageSearch.start(Navigation(Tab.Library).push(Route.Map()), free, LibraryView.Both, me)
    val start = de.opennoodle.gallery.core.rest.search.SearchStart.words("dog")
    val library = PageSearch.library(map, free, LibraryView.Both, me, start, de.opennoodle.gallery.core.rest.search.SearchSpaces())!!
    assertEquals(Tab.Photos to emptyList<Page>(), library.tab to library.pages)
    assertEquals(SearchState().submit("dog"), PageSearch.stateOf(library.search!!))
    assertNull("the map's own search is over", library.list)
    assertEquals(map.endList(), library.endSearch())
  }

  @Test
  fun `search opens on the page on top, with where its grid stands`() {
    val album = Navigation(Tab.Library).push(Route.Album(a))
    val at = SearchAnchor(1, 2, 3, 4)
    val searched = PageSearch.start(album, free, LibraryView.Both, me) { page -> at.takeIf { page == album.topPage } }
    assertEquals(SearchAt(Tab.Library, 1, album.topPage, PageSearch.encode(SearchScope.Album("$a")), "", at), searched.search)
    assertEquals(album.pages, searched.pages)
  }

  @Test
  fun `a page without a scope sends search to the Library, on the Photos tab's first page`() {
    val settings = Navigation(Tab.Library).push(Route.Settings)
    val searched = PageSearch.start(settings, free, LibraryView.Spaces, me)
    assertEquals(Tab.Photos, searched.tab)
    assertEquals(emptyList<Page>(), searched.pages)
    assertEquals(SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), PageSearch.encode(SearchScope.Photos(LibraryView.Spaces))), searched.search)
  }

  @Test
  fun `read-only mode opens nothing`() {
    val start = Navigation()
    assertSame(start, PageSearch.start(start, Policy(readOnly = true), LibraryView.Both, me))
  }

  @Test
  fun `what is asked reads back, and a scope this version cannot read is no search`() {
    val state = SearchState().place(PlacePick("Japan")).submit("beach")
    val at = PageSearch.start(Navigation(), free, LibraryView.Both, me, state).search!!
    assertEquals(SearchScope.Photos(), PageSearch.scopeOf(at))
    assertEquals(state, PageSearch.stateOf(at))
    assertEquals("nothing asked is stored as nothing", "", PageSearch.start(Navigation(), free, LibraryView.Both, me).search!!.state)
    assertNull(PageSearch.scopeOf(at.copy(scope = """{"type":"Elsewhere"}""")))
    assertEquals("a state that cannot be read is no filter", SearchState(), PageSearch.stateOf(at.copy(state = "{")))
  }

  /**
   * The entry points: from an album open in the Library tab with a search on it, the viewer's Similar photos opens the
   * Library on the Photos tab's first page, in place of that search, with the photo, Photos only and relevance; a tag chip with that
   * tag alone; a person's Search with their token. A space's person whose space isn't in the timeline opens nothing, nor does anything
   * in read-only mode.
   */
  @Test
  fun `entry points open the Library in place of any search`() {
    val spaces = de.opennoodle.gallery.core.rest.search.SearchSpaces(emptySet())
    val now = PageSearch.start(Navigation(Tab.Library).push(Route.Album(a)), free, LibraryView.Both, me, SearchState().place(PlacePick("Japan")))
    fun open(start: de.opennoodle.gallery.core.rest.search.SearchStart) = PageSearch.library(now, free, LibraryView.Both, me, start, spaces)

    val similar = open(de.opennoodle.gallery.core.rest.search.SearchStart.similar("$b"))!!
    assertEquals(Tab.Photos, similar.tab)
    assertEquals(emptyList<Page>(), similar.pages)
    val at = similar.search!!
    assertEquals(0, at.depth)
    assertEquals(Page.rootOf(Tab.Photos), at.page)
    assertEquals(SearchScope.Photos(), PageSearch.scopeOf(at))
    assertEquals(SearchState().similarTo("$b"), PageSearch.stateOf(at))

    val tag = open(de.opennoodle.gallery.core.rest.search.SearchStart.tag("t1", "Kyoto"))!!
    assertEquals(
      "that tag alone",
      de.opennoodle.gallery.core.rest.search.Filters(tags = listOf(de.opennoodle.gallery.core.rest.search.TagPick("t1", "Kyoto"))),
      PageSearch.stateOf(tag.search!!).filters,
    )
    val person = open(de.opennoodle.gallery.core.rest.search.SearchStart.person(SearchScope.PersonalPerson("$a", "Anna")))!!
    assertEquals("bare, with no space in the timeline", listOf("$a"), PageSearch.stateOf(person.search!!).filters.people.map { it.filterId })
    assertNull(open(de.opennoodle.gallery.core.rest.search.SearchStart.person(SearchScope.SpacePerson("$b", "$a", "Ben"))))
    assertNull(PageSearch.library(now, Policy(readOnly = true), LibraryView.Both, me, de.opennoodle.gallery.core.rest.search.SearchStart.tag("t1", "Kyoto"), spaces))
  }

  /**
   * Given Spaces → a space → its people → a space person, whose space the timeline shows, when the person's Search opens the Library,
   * then the Spaces tab's pages are kept as the search's way back, named by the person's page, with where its grid stood; ending the
   * search shows that page again. From the Photos tab's first page there is nothing to keep.
   */
  @Test
  fun `an entry point keeps the stack it left, and ending the search goes back to it`() {
    val spaces = de.opennoodle.gallery.core.rest.search.SearchSpaces(setOf("$b"))
    val person = Navigation().select(Tab.Spaces, free).push(Route.Space(b)).push(Route.SpacePeople(b)).push(Route.Person(a, b))
    val named = SearchScope.SpacePerson("$b", "$a", "Grandma Rose")
    val anchor = SearchAnchor(1, 2, 3, 4)
    val library = PageSearch.library(person, free, LibraryView.Both, me, de.opennoodle.gallery.core.rest.search.SearchStart.person(named), spaces) { anchor }!!
    assertEquals(Tab.Photos to emptyList<Page>(), library.tab to library.pages)
    val stop = library.search!!.trail.single()
    assertEquals(Tab.Spaces, stop.tab)
    assertEquals(3, stop.depth)
    assertEquals(person.topPage, stop.page)
    assertEquals(person.pages, stop.pages)
    assertEquals(named, PageSearch.scopeOf(library.search!!.copy(scope = stop.scope)))
    assertEquals(anchor, stop.anchor)
    assertEquals(person, library.endSearch())

    val fromLibrary = PageSearch.library(Navigation(), free, LibraryView.Both, me, de.opennoodle.gallery.core.rest.search.SearchStart.tag("t1", "Kyoto"), spaces)!!
    assertEquals(emptyList<de.opennoodle.gallery.core.model.SearchStopAt>(), fromLibrary.search!!.trail)
  }

  @Test
  fun `the dock's Search opens typing with a search of photos, and only then`() = runTest {
    fun opens(from: Navigation, policy: Policy = free): Boolean {
      val typing = TypingModel(backgroundScope)
      PageSearch.typing(typing) { now, with -> PageSearch.start(now, with, LibraryView.Both, me) }(from, policy)
      return typing.wanted.value
    }
    assertTrue("the Library", opens(Navigation()))
    assertTrue("an album", opens(Navigation(Tab.Albums).push(Route.Album(a))))
    assertTrue("a person", opens(Navigation(Tab.Library).push(Route.People).push(Route.Person(a))))
    assertTrue("a list of photos", opens(Navigation(Tab.Library).push(Route.Photos(PhotoList.Favorites))))
    assertTrue("a page without a scope searches the Library", opens(Navigation(Tab.Library)))
    assertFalse("a list opens its own keyboard: the next search of photos must not find it asked for", opens(Navigation(Tab.Albums)))
    assertFalse("read-only mode opens nothing", opens(Navigation(), Policy(readOnly = true)))
    val open = PageSearch.start(Navigation(), free, LibraryView.Both, me)
    assertFalse("already open", opens(open))
  }
}
