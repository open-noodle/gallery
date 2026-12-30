package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.Tab
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The search follows the pages (iOS `ShellSearchMoveTests`): a page with a scope
 * opened over the search's page moves the search there with its filters; Back and "Library" bring it back; ✕ ends it where the user
 * is, with every page search pushed still in the stack. The translation itself is `fixtures/search_scope`'s.
 */
class SearchMovesTest {
  private val trip = RemoteId(1, 2)
  private val family = RemoteId(1, 3)
  private val anchor = SearchAnchor(0, 11, 0, 240)
  private val anna = PersonPick("person:anna", "Anna", "anna", "user-person")
  private val pia = PersonPick("pia", "Pia", "pia", "space-person", "$family")
  private val kyoto = PlacePick("Japan", city = "Kyoto")

  /** The timeline shows the Work space, not Family. */
  private val spaces = SearchSpaces(setOf("work"))

  /** What App says the page on top searches (PageSearch's rule for these routes). */
  private val scopeOf: (Route) -> SearchScope? = { route ->
    when (route) {
      is Route.Album -> SearchScope.Album("${route.id}")
      is Route.Space -> SearchScope.Space("${route.id}")
      is Route.Tag -> SearchScope.Tag(route.path, route.ids.map { "$it" })
      else -> null
    }
  }

  /** As App's navigation does it: each change, then the search following it, and what it said it dropped. */
  private inner class Nav(var now: Navigation) {
    val told = mutableListOf<Pair<List<String>, SearchScope>>()

    fun navigate(change: (Navigation) -> Navigation) {
      val after = change(now)
      val moved = SearchMoves.follow(now, after, scopeOf, spaces)
      now = moved?.navigation ?: after
      moved?.let(::tell)
    }

    fun tell(moved: SearchMoved) {
      if (moved.dropped.people.isNotEmpty()) told += moved.dropped.people.map { it.name } to moved.into
    }

    fun library() = SearchMoves.library(now, SearchScope.Photos(), anchor, spaces)?.also { now = it.navigation; tell(it) }

    fun backTo() = SearchMoves.back(now, scopeOf, spaces)?.also { now = it.navigation; tell(it) }

    val search: SearchStack? get() = now.search?.let(SearchStack::of)
  }

  private fun searching(start: Navigation, edit: (Filters) -> Filters = { it.copy(people = listOf(anna), place = kyoto) }): Nav {
    val state = SearchState(edit(Filters()))
    val scope = start.pages.lastOrNull()?.route?.let(scopeOf) ?: SearchScope.Photos()
    val at = SearchAt(start.tab, start.pages.size, start.topPage, SearchJson.encode(scope), SearchJson.encode(state), anchor)
    return Nav(start.search(at, Policy()))
  }

  @Test
  fun `opening an album over the Library's search moves it there, Anna in the album's words, Kyoto kept, from the top`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    val s = nav.search!!
    assertEquals(SearchScope.Album("$trip"), s.scope)
    assertEquals(Tab.Photos to 1, s.tab to s.depth)
    assertEquals(nav.now.topPage, s.page)
    assertNull(s.anchor)
    assertEquals(listOf("anna"), s.state.filters.people.map { it.filterId })
    assertEquals(kyoto, s.state.filters.place)
    assertEquals(SearchScope.Photos(), s.backStop!!.scope)
    assertEquals(emptyList<Any>(), nav.told)
  }

  @Test
  fun `moving on into a space says who was dropped`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    nav.navigate { it.push(Route.Space(family)) }
    assertEquals(SearchScope.Space("$family") to 2, nav.search!!.scope to nav.search!!.depth)
    assertEquals(emptyList<PersonPick>(), nav.search!!.state.filters.people)
    assertEquals(listOf(listOf("Anna") to SearchScope.Space("$family")), nav.told)
  }

  @Test
  fun `back walks the way back with what was added, and drops whom the Library cannot take`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    nav.navigate { it.push(Route.Space(family)) }
    nav.navigate { it.searched { at -> at.copy(state = SearchJson.encode(SearchJson.state(at.state).let { s -> s.copy(filters = s.filters.copy(people = listOf(pia), minRating = 3)) })) } }
    nav.navigate { it.back()!! }
    assertEquals(SearchScope.Album("$trip") to 1, nav.search!!.scope to nav.search!!.depth)
    assertEquals(listOf("space-person:pia", "anna"), nav.search!!.state.filters.people.map { it.filterId })
    nav.navigate { it.back()!! }
    val s = nav.search!!
    assertEquals(emptyList<Page>(), nav.now.pages)
    assertEquals(SearchScope.Photos() to anchor, s.scope to s.anchor)
    assertEquals(listOf(anna), s.state.filters.people)
    assertEquals(kyoto to 3, s.state.filters.place to s.state.filters.minRating)
    assertEquals(listOf("Pia") to SearchScope.Photos(), nav.told.last())
    nav.navigate { it.back()!! }
    assertNull("on its first page Back ends it", nav.now.search)
  }

  /** A tag's page is that tag; the tags chosen elsewhere wait for the way back. */
  @Test
  fun `a tag's page takes no other tag and gives them back`() {
    val nav = searching(Navigation()) { it.copy(people = listOf(anna), tags = listOf(TagPick("t", "Snow"))) }
    nav.navigate { it.push(Route.Tag("Trips", listOf(trip))) }
    assertEquals(SearchScope.Tag("Trips", listOf("$trip")), nav.search!!.scope)
    assertEquals(emptyList<TagPick>() to 1, nav.search!!.state.filters.tags to nav.search!!.state.filters.people.size)
    nav.navigate { it.back()!! }
    assertEquals(listOf(TagPick("t", "Snow")), nav.search!!.state.filters.tags)
  }

  @Test
  fun `two pages left at once walk back through both`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    nav.navigate { it.push(Route.Space(family)) }
    nav.navigate { it.leave(it.pages.first().id) }
    assertEquals(SearchScope.Photos(), nav.search!!.scope)
    assertEquals(listOf(anna), nav.search!!.state.filters.people)
  }

  @Test
  fun `leaving below the page it started on ends it, where its way back ends`() {
    val nav = searching(Navigation().push(Route.Album(trip)))
    nav.navigate { it.push(Route.Space(family)) }
    nav.navigate { it.leave(it.pages.first().id) }
    assertNull(nav.now.search)
  }

  @Test
  fun `on the page it started on Back still ends it first, and the page stays`() {
    val nav = searching(Navigation().select(Tab.Spaces, Policy()).push(Route.Album(trip)))
    nav.navigate { it.push(Route.Space(family)) }
    nav.navigate { it.back()!! }
    assertEquals(SearchScope.Album("$trip"), nav.search!!.scope)
    assertNull(nav.now.search!!.backStop)
    nav.navigate { it.back()!! }
    assertNull(nav.now.search)
    assertEquals(listOf<Route>(Route.Album(trip)), nav.now.pages.map { it.route })
  }

  @Test
  fun `closed on a page it moved to, the pushed pages stay, and Back walks them with no search`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    nav.navigate { it.push(Route.Space(family)) }
    nav.navigate { it.search(null, Policy()) }
    assertEquals(listOf<Route>(Route.Album(trip), Route.Space(family)), nav.now.pages.map { it.route })
    nav.navigate { it.back()!! }
    assertNull(nav.now.search)
    assertEquals(listOf<Route>(Route.Album(trip)), nav.now.pages.map { it.route })
  }

  @Test
  fun `a page without a scope still ends it, and a photo opened from it keeps it`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    nav.navigate { it.push(Route.Asset(trip)) }
    assertEquals(SearchScope.Album("$trip"), nav.search!!.scope)
    nav.navigate { it.back()!! }
    nav.navigate { it.push(Route.Settings) }
    assertNull(nav.now.search)
  }

  @Test
  fun `Library in the Photos tab closes its pages back to it, with Anna, what was added since, and where its grid stood`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    nav.navigate { it.push(Route.Space(family)) }
    nav.navigate { it.searched { at -> at.copy(state = SearchJson.encode(SearchJson.state(at.state).let { s -> s.copy(filters = s.filters.copy(minRating = 2)) })) } }
    nav.library()
    val s = nav.search!!
    assertEquals(Tab.Photos to emptyList<Page>(), nav.now.tab to nav.now.pages)
    assertEquals(SearchScope.Photos() to 0, s.scope to s.depth)
    assertEquals(Page.rootOf(Tab.Photos) to anchor, s.page to s.anchor)
    assertEquals(emptyList<SearchStop>(), s.trail)
    assertEquals(listOf(anna) to 2, s.state.filters.people to s.state.filters.minRating)
  }

  @Test
  fun `Library from another tab keeps that tab's page, and Back to it comes back with the search and its filters`() {
    val nav = searching(Navigation().select(Tab.Spaces, Policy()).push(Route.Space(family))) { it.copy(people = listOf(pia), place = kyoto) }
    val kept = nav.now.pages
    nav.library()
    assertEquals(Tab.Photos to emptyList<Page>(), nav.now.tab to nav.now.pages)
    assertEquals(SearchScope.Photos() to 0, nav.search!!.scope to nav.search!!.depth)
    assertEquals(emptyList<PersonPick>() to kyoto, nav.search!!.state.filters.people to nav.search!!.state.filters.place)
    assertEquals(listOf(listOf("Pia") to SearchScope.Photos()), nav.told)
    assertEquals(kept, nav.search!!.trail.last().pages)
    assertNull("its way back is in another tab: Back on the Library ends the search", nav.now.search!!.backStop)

    nav.navigate { it.searched { at -> at.copy(state = SearchJson.encode(SearchJson.state(at.state).let { s -> s.copy(filters = s.filters.copy(minRating = 4)) })) } }
    nav.backTo()
    assertEquals(Tab.Spaces to kept, nav.now.tab to nav.now.pages)
    val s = nav.search!!
    assertEquals(SearchScope.Space("$family") to 1, s.scope to s.depth)
    assertEquals(kept.single().id, s.page)
    assertEquals(listOf(pia) to 4, s.state.filters.people to s.state.filters.minRating)
    assertNull("the page it started on again", nav.now.search!!.backStop)
  }

  @Test
  fun `Back to in the same tab is Back`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    nav.navigate { it.push(Route.Space(family)) }
    nav.backTo()
    assertEquals(listOf<Route>(Route.Album(trip)), nav.now.pages.map { it.route })
    assertEquals(SearchScope.Album("$trip"), nav.search!!.scope)
  }

  @Test
  fun `the way back is restored after the process ended`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    val again = Json.decodeFromString<Navigation>(Json.encodeToString(nav.now)).restored(Policy())
    assertEquals(nav.now, again)
    val back = Nav(again)
    back.navigate { it.back()!! }
    assertEquals(SearchScope.Photos(), back.search!!.scope)
    assertEquals(listOf(anna), back.search!!.state.filters.people)
  }

  @Test
  fun `a filter set where a page fixes it is kept on the way back, only left unsent there`() {
    val nav = searching(Navigation()) { it.copy(album = AlbumFilter.NotInAlbum) }
    nav.navigate { it.push(Route.Album(trip)) }
    assertEquals(AlbumFilter.Any, nav.search!!.state.filters.album)
    nav.navigate { it.push(Route.Space(family)) }
    nav.navigate { it.searched { at -> at.copy(state = SearchJson.encode(SearchJson.state(at.state).let { s -> s.copy(filters = s.filters.copy(album = AlbumFilter.InAlbum)) })) } }
    nav.navigate { it.back()!! }
    assertEquals("kept in the album, where it is not sent", AlbumFilter.InAlbum, nav.search!!.state.filters.album)
    nav.navigate { it.back()!! }
    assertEquals("and the Library's own is replaced by it", AlbumFilter.InAlbum, nav.search!!.state.filters.album)
  }

  @Test
  fun `a scope this version cannot read on the way back drops the search`() {
    val nav = searching(Navigation())
    nav.navigate { it.push(Route.Album(trip)) }
    val broken = nav.now.searched { at -> at.copy(trail = at.trail.map { it.copy(scope = """{"type":"Elsewhere"}""") }) }
    assertNull(SearchStack.of(broken.search!!))
    assertTrue(SearchStack.of(nav.now.search!!) != null)
  }
}
