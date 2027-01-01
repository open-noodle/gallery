package de.opennoodle.gallery.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTest {
  private val id = checkNotNull(RemoteId.parse("0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9"))
  private val free = Policy()
  private val readOnly = Policy(readOnly = true)

  private fun Navigation.routes() = pages.map { it.route }

  /** A search on the page on top now. */
  private fun Navigation.searchHere(policy: Policy = free) = search(SearchAt(tab, pages.size, topPage, "{}"), policy)

  @Test
  fun `it starts on Photos with nothing above it`() = assertEquals(Navigation(Tab.Photos, null, emptyList()), Navigation())

  @Test
  fun `back goes from a page to the tab, from a tab to Photos, and from Photos out`() {
    val start = Navigation().select(Tab.Library, free).push(Route.Album(id)).push(Route.Asset(id))
    val steps = generateSequence<Navigation>(start) { it.back() }.toList()
    assertEquals(
      listOf(
        Tab.Library to listOf(Route.Album(id), Route.Asset(id)), Tab.Library to listOf(Route.Album(id)), Tab.Library to emptyList(),
        Tab.Photos to emptyList(),
      ),
      steps.map { it.tab to it.routes() },
    )
    assertNull(steps.last().back())
  }

  @Test
  fun `back leaves the search before the tab`() {
    val searching = Navigation().select(Tab.Library, free).searchHere()
    assertTrue(searching.searching)
    assertEquals(Navigation(Tab.Library), searching.back())
  }

  @Test
  fun `a search on a page ends with the first back, which stays on the page, and the next leaves it`() {
    val album = Navigation().push(Route.Album(id))
    val searching = album.searchHere()
    assertEquals(SearchAt(Tab.Photos, 1, album.pages.single().id, "{}"), searching.search)
    assertEquals(album, searching.back())
    assertEquals(Navigation(nextPage = 1), searching.back()!!.back())
  }

  @Test
  fun `a page pushed over the search's page ends it, but a photo opened from it does not`() {
    val searching = Navigation().push(Route.Album(id)).searchHere()
    assertNull(searching.push(Route.Settings).search)
    val photo = searching.push(Route.Asset(id))
    assertEquals(searching.search, photo.search)
    assertEquals("back leaves the photo first", searching.search, photo.back()!!.search)
    assertEquals(searching.pages, photo.back()!!.pages)
  }

  /** Library → an album the search moved to: the album's page is the search's, with the Library as its way back. */
  private fun moved(): Navigation {
    val library = Navigation().searchHere()
    val album = library.push(Route.Album(id))
    val stop = SearchStopAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}", dropped = "{\"people\":[]}")
    return album.search(SearchAt(Tab.Photos, 1, album.topPage, "{\"album\":1}", trail = listOf(stop)), free)
  }

  @Test
  fun `on a page the search moved to, back leaves the page, and the search follows it, and on its first page it ends`() {
    val moved = moved()
    assertEquals(Page.rootOf(Tab.Photos), moved.search!!.backStop!!.page)
    val back = moved.back()!!
    assertEquals("the page leaves, not the search", emptyList<Route>(), back.routes())
    assertNull("left to the search's walk back", back.search)
    assertNull("a stop of another tab is no way back", moved.searched { it.copy(trail = it.trail.map { s -> s.copy(tab = Tab.Albums) }) }.search!!.backStop)
    assertNull("nor one as deep", moved.searched { it.copy(trail = it.trail.map { s -> s.copy(depth = 1) }) }.search!!.backStop)
  }

  @Test
  fun `the way back is kept after process death, and with it the pages of a tab the search left`() {
    val moved = moved().searched { it.copy(trail = it.trail + SearchStopAt(Tab.Albums, 1, 7, "{}", pages = listOf(Page(7, Route.Album(id))))) }
    val again = Json.decodeFromString<Navigation>(Json.encodeToString(moved))
    assertEquals(moved, again)
    assertEquals(moved, again.restored(free))
    assertEquals("a search saved before there was a way back has none", emptyList<SearchStopAt>(), Json.decodeFromString<SearchAt>("""{"tab":"Photos","depth":0,"page":-1,"scope":"{}"}""").trail)
  }

  /** Spaces → a space → its people → Grandma Rose, whose Search searched the Library: the Spaces stack kept as the way back. */
  private fun fromPerson(): Pair<Navigation, Navigation> {
    val person = Navigation().select(Tab.Spaces, free).push(Route.Space(id)).push(Route.SpacePeople(id)).push(Route.Person(id, id))
    val stop = SearchStopAt(Tab.Spaces, 3, person.topPage, "{}", pages = person.pages)
    val library = person.copy(tab = Tab.Photos, pages = emptyList())
      .search(SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}", trail = listOf(stop)), free)
    return person to library
  }

  /**
   * Given a search a page of another tab started in the Library (entry points), when it ends by ✕ or by Back, then
   * that tab is shown again with its pages as they were, the person page on top, and Back goes on through them.
   */
  @Test
  fun `a search started from another tab's page ends back on that page`() {
    val (person, library) = fromPerson()
    assertEquals(person, library.endSearch())
    assertEquals(person, library.back())
    assertEquals("Back then goes on through the tab's pages", listOf(Route.Space(id), Route.SpacePeople(id)), person.back()!!.routes())
    assertEquals("the plain ending is as before", Navigation(), Navigation().searchHere().endSearch())
    assertEquals("read-only mode has no search to end", library.readOnly(), library.readOnly().endSearch())
  }

  /** Given such a search moved on within the Photos tab, then ✕ ends it where it is: the way back is Back's, step by step. */
  @Test
  fun `a search moved on from the Library ends where it is`() {
    val (_, library) = fromPerson()
    val album = library.push(Route.Album(id))
    val moved = album.search(
      SearchAt(Tab.Photos, 1, album.topPage, "{}", trail = library.search!!.trail + SearchStopAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}")),
      free,
    )
    val ended = moved.endSearch()
    assertNull(ended.search)
    assertEquals(Tab.Photos to listOf<Route>(Route.Album(id)), ended.tab to ended.routes())
  }

  @Test
  fun `the search goes with its page`() {
    val searching = Navigation().push(Route.Settings).push(Route.Album(id)).searchHere()
    assertNull(searching.leave(searching.pages.last().id).search)
    assertNull(searching.leave(searching.pages.first().id).search)
    assertEquals("a page above it leaves alone", searching.search, searching.push(Route.Asset(id)).let { it.leave(it.pages.last().id) }.search)
  }

  @Test
  fun `another place leaves the search`() {
    val searching = Navigation().searchHere()
    assertEquals(Navigation(Tab.Library), searching.select(Tab.Library, free))
    assertEquals(Navigation(Tab.Photos), searching.select(Tab.Photos, free))
  }

  @Test
  fun `a restored search stays only on its own page, at its depth, and not in read-only mode`() {
    val searching = Navigation().push(Route.Album(id)).searchHere()
    assertEquals(searching, searching.restored(free))
    assertNull(searching.restored(readOnly).search)
    assertNull("another tab", searching.copy(tab = Tab.Library).restored(free).search)
    assertNull("another depth", searching.copy(pages = emptyList()).restored(free).search)
    assertNull("another page", searching.searched { it.copy(page = 99) }.restored(free).search)
    assertEquals("the tab's first page", Page.rootOf(Tab.Photos), Navigation().searchHere().search!!.page)
  }

  @Test
  fun `the same page is not opened twice in a row`() {
    val once = Navigation().push(Route.Settings)
    assertEquals(once, once.push(Route.Settings))
    assertEquals(3, once.push(Route.Logs).push(Route.Settings).pages.size)
  }

  @Test
  fun `two visits to one page are two pages`() {
    val pages = Navigation().push(Route.Space(id)).push(Route.Person(id)).push(Route.Space(id)).pages
    assertNotEquals(pages[0].id, pages[2].id)
    assertEquals(pages[0].route, pages[2].route)
    val again = Navigation().push(Route.Logs).back()!!.push(Route.Logs).pages.single()
    assertNotEquals("a page that was left starts over", Navigation().push(Route.Logs).pages.single().id, again.id)
  }

  @Test
  fun `a page of what is gone becomes that of what stayed, wherever it is`() {
    val (gone, stays) = Route.Person(RemoteId(1, 1)) to Route.Person(RemoteId(1, 2))
    val pages = Navigation().push(Route.People).push(gone).push(Route.Space(id)).push(gone)
    val now = pages.replace(gone, stays)
    assertEquals(listOf(Route.People, stays, Route.Space(id), stays), now.routes())
    assertEquals("the same visits", pages.pages.map { it.id }, now.pages.map { it.id })
    assertEquals("not once more over itself", listOf<Route>(Route.People, stays), Navigation().push(Route.People).push(stays).push(gone).replace(gone, stays).routes())
    assertEquals(now, now.replace(gone, stays))
    // A search of the page that is gone ends; one that lies under it goes on.
    val on = Navigation().push(Route.People).push(gone)
    val search = SearchAt(on.tab, 2, on.topPage, "{}")
    assertEquals(null, on.search(search, free).replace(gone, stays).search)
    val under = search.copy(depth = 1, page = on.pages[0].id)
    assertEquals(under, on.search(under, free).replace(gone, stays).search)
  }

  @Test
  fun `a page leaves only while it is there`() {
    val two = Navigation().push(Route.Settings).push(Route.Logs)
    val (settings, logs) = two.pages
    assertEquals(listOf(Route.Settings), two.leave(logs.id).routes())
    assertEquals("what lies above goes with it", emptyList<Route>(), two.leave(settings.id).routes())
    assertEquals("a gesture that ended too late", two, two.leave(99))
  }

  @Test
  fun `the locked folder is left with all that lies on it`() {
    val inside = Navigation().select(Tab.Library, free).push(Route.Partners).push(Route.LockedFolder)
    assertEquals(true, inside.isInLocked)
    assertEquals(listOf(Route.Partners), inside.withoutLocked().routes())
    val above = inside.push(Route.Logs)
    assertEquals("a page on top of it is not it", false, above.isInLocked)
    assertEquals(listOf(Route.Partners), above.withoutLocked().routes())
    val elsewhere = Navigation().push(Route.Settings)
    assertEquals(elsewhere, elsewhere.withoutLocked())
  }

  @Test
  fun `read-only mode shows Photos and nothing else`() {
    val locked = Navigation().select(Tab.Library, free).searchHere().push(Route.Settings).readOnly()
    assertEquals(Navigation(), locked.copy(nextPage = 0))
    assertEquals("and a later page is a new one", 1, locked.push(Route.Settings).pages.single().id)
    assertEquals(Tab.Photos, Navigation().select(Tab.Library, readOnly).tab)
    assertEquals(false, Navigation().searchHere(readOnly).searching)
    assertEquals("settings stay open to it, to leave the mode", listOf(Route.Settings), Navigation().push(Route.Settings).routes())
  }

  @Test
  fun `everything is there again after process death`() {
    val before = Navigation().select(Tab.Spaces, free).push(Route.Space(id)).searchHere().searched { it.copy(state = "{\"q\":1}", anchor = SearchAnchor(1, 2, 3, 4)) }.push(Route.Asset(id)).push(Route.Memory()).push(Route.HeaderSettings("https://a"))
    assertEquals(before, Json.decodeFromString<Navigation>(Json.encodeToString(before)))
    assertNotEquals("and new pages are still new", before.pages.last().id, Json.decodeFromString<Navigation>(Json.encodeToString(before)).push(Route.Logs).pages.last().id)
  }

  // A list's search (iOS `ShellListSearchTests`)

  @Test
  fun `a list is searched where it is, and ends with its x`() {
    val open = Navigation().select(Tab.Spaces, free).searchList(free)
    assertEquals(ListSearchAt(Tab.Spaces, 0, Page.rootOf(Tab.Spaces)), open.listSearch)
    assertTrue(open.listShown)
    assertEquals("no session, no other tab", Tab.Spaces to false, open.tab to open.searching)
    assertNull(open.endList().listSearch)
    val people = Navigation().select(Tab.Library, free).push(Route.People).searchList(free)
    assertEquals(ListSearchAt(Tab.Library, 1, people.pages.single().id), people.listSearch)
    assertNull("not in read-only mode", Navigation().select(Tab.Albums, free).searchList(readOnly).listSearch)
  }

  @Test
  fun `an item opened covers the list's search, and back brings it back as it was`() {
    val open = Navigation().select(Tab.Albums, free).searchList(free)
    val covered = open.push(Route.Album(id))
    assertTrue(covered.listSearch != null && !covered.listShown)
    val back = checkNotNull(covered.back())
    assertTrue(back.listShown)
    assertEquals(open.listSearch, back.listSearch)
  }

  @Test
  fun `a session on the item waits over the list's search`() {
    val covered = Navigation().select(Tab.Albums, free).searchList(free).push(Route.Album(id)).searchHere()
    assertTrue(covered.searching && covered.listSearch != null)
    val ended = checkNotNull(covered.back())
    assertTrue("the session first", !ended.searching && ended.listSearch != null && !ended.listShown)
    assertTrue(checkNotNull(ended.back()).listShown)
  }

  @Test
  fun `back on the list ends its search first, and the next back leaves the page`() {
    val open = Navigation().select(Tab.Library, free).push(Route.People).searchList(free)
    val ended = checkNotNull(open.back())
    assertEquals(listOf(Route.People), ended.routes())
    assertNull(ended.listSearch)
    assertEquals(emptyList<Route>(), checkNotNull(ended.back()).routes())
    val tab = Navigation().select(Tab.Albums, free).searchList(free)
    assertEquals("on a tab's own page too", Tab.Albums to null, checkNotNull(tab.back()).let { it.tab to it.list })
  }

  @Test
  fun `leaving the list's page, another tab, its own tab, or read-only mode ends its search`() {
    val places = Navigation().select(Tab.Library, free).push(Route.Places).searchList(free)
    assertNull("the page left", places.leave(places.pages.single().id).list)
    assertNull("the pages closed under it", places.copy(pages = emptyList()).listSearch)
    assertNull("and the same page opened again is not it", places.copy(pages = emptyList()).push(Route.Places).listSearch)
    val albums = Navigation().select(Tab.Albums, free).searchList(free)
    assertNull("another tab", albums.select(Tab.Spaces, free).list)
    assertNull("its own tab", albums.select(Tab.Albums, free).list)
    assertNull("read-only", albums.readOnly().list)
  }

  @Test
  fun `a list's search is kept when the window turns, not after the process ended`() {
    val open = Navigation().select(Tab.Albums, free).searchList(free).push(Route.Album(id))
    val saved = Json.decodeFromString<Navigation>(Json.encodeToString(open))
    assertEquals(open, saved)
    assertNull(saved.restored(free).list)
  }

  // Settings in two panes

  @Test
  fun `in two panes a section stands beside the list`() {
    val open = Navigation().push(Route.Settings)
    val theme = open.openSection(Route.PreferenceSettings, beside = true)
    assertEquals(listOf(Route.Settings, Route.PreferenceSettings), theme.routes())
    val logs = theme.openSection(Route.Logs, beside = true)
    assertEquals("one at a time", listOf(Route.Settings, Route.Logs), logs.routes())
    assertEquals("back leaves both", Navigation().pages, logs.back(beside = true)!!.pages)
    assertEquals("the window became narrow: back to the list first", listOf(Route.Settings), logs.back()!!.routes())
  }

  @Test
  fun `in one pane a section is a page of its own`() {
    val open = Navigation().push(Route.Settings).openSection(Route.PreferenceSettings, beside = false)
    assertEquals(listOf(Route.Settings, Route.PreferenceSettings), open.routes())
    assertEquals(listOf(Route.Settings), open.back()!!.routes())
  }

  @Test
  fun `a page above a section closes on its own`() {
    val headers = Navigation().push(Route.Settings).openSection(Route.AdvancedSettings, beside = true).push(Route.HeaderSettings("https://a"))
    assertEquals(listOf(Route.Settings, Route.AdvancedSettings), headers.back(beside = true)!!.routes())
    assertEquals(
      "settings opened from a page",
      listOf(Route.Album(id)),
      Navigation().push(Route.Album(id)).push(Route.Settings).openSection(Route.Logs, beside = true).back(beside = true)!!.routes(),
    )
  }

  @Test
  fun `the list and its section are one page only side by side`() {
    val deep = Navigation().push(Route.Album(id)).push(Route.Settings).openSection(Route.AdvancedSettings, beside = true).push(Route.HeaderSettings("https://a"))
    val (album, list, section, headers) = deep.pages
    assertEquals(listOf(ShownPage(album), ShownPage(list, section), ShownPage(headers)), deep.shown(beside = true))
    assertEquals(deep.pages.map { ShownPage(it) }, deep.shown(beside = false))
    val bare = Navigation().push(Route.Settings)
    assertEquals(listOf(ShownPage(bare.pages.single())), bare.shown(beside = true))
    val both = Navigation().push(Route.Settings).push(Route.PreferenceSettings).push(Route.Logs)
    assertEquals("one beside the list, the next above it", listOf(Route.PreferenceSettings, null), both.shown(beside = true).map { it.section?.route })
    val logs = Navigation().push(Route.Logs)
    assertEquals("a section without its list", listOf(ShownPage(logs.pages.single())), logs.shown(beside = true))
  }

  @Test
  fun `a photo of a space's page comes back among the space's photos, and one kept before spaces did still reads`() {
    val kept = Json.encodeToString(Navigation.serializer(), Navigation().push(Route.Asset(id, space = id)))
    assertEquals(Route.Asset(id, space = id), Json.decodeFromString(Navigation.serializer(), kept).pages.single().route)
    val older = kept.replace(Regex(""",?"space":"[^"]*""""), "")
    assertTrue(older, "space" !in older)
    assertEquals(Route.Asset(id), Json.decodeFromString(Navigation.serializer(), older).pages.single().route)
  }
}
