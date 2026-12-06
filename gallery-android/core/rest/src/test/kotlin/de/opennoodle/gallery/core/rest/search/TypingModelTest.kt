package de.opennoodle.gallery.core.rest.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typing's model (iOS `TypingModelTests`, `TypingActsTests`; Android search spec 4.4, 6.1): what a row does, and what it keeps. */
@OptIn(ExperimentalCoroutinesApi::class)
class TypingModelTest {
  private val library = OpenSearch(SearchScope.Photos(), SearchState())

  private fun TestScope.model() = TypingModel(backgroundScope)

  private val photo = de.opennoodle.gallery.core.model.AssetRef(de.opennoodle.gallery.core.model.RowKey(1, 1), de.opennoodle.gallery.core.model.RemoteId(1, 1))

  /**
   * Given the field opened and closed again and again, then the albums and spaces typing moves to are followed while it is open, once,
   * and let go when it closes (iOS fix, 2026-12-06: each opening left both lists followed for good, and every leftover read each album
   * and space again at every change, slowing every page opened after it).
   */
  @Test
  fun `the lists are followed only while typing is open`() = runTest(UnconfinedTestDispatcher()) {
    var now = 0
    var most = 0
    val typing = model()
    typing.lists = flow {
      now += 1
      most = maxOf(most, now)
      try {
        emit(listOf(SearchScopeEntry(SearchScope.Album("a"), "Trip", 3)))
        awaitCancellation()
      } finally {
        now -= 1
      }
    }
    repeat(3) {
      typing.open()
      typing.open()
      runCurrent()
      assertEquals("followed while open", 1, now)
      assertEquals(listOf("Trip"), typing.scopes.value.map { it.name })
      typing.close()
      runCurrent()
      assertEquals("let go when it closes", 0, now)
    }
    assertEquals("never two at once", 1, most)
    typing.close()
    assertFalse(typing.isOpen.value)
  }

  /** Given a row tapped, then a filter changes the session and empties the field; More actions types `>`; a move asks App's hook. */
  @Test
  fun `rows change the session or ask App`() = runTest {
    var state = SearchState()
    val typing = model()
    typing.change = { state = it(state) }
    typing.type("fav")
    val c = typing.context(library, Options(), null)
    typing.perform(TypingEffect.AddFilter(SearchWidgetId.Favorites, WidgetOption("on", WidgetText.Key("favorites"))), c)
    assertTrue(state.filters.favoritesOnly)
    assertEquals("", typing.text.value)
    typing.perform(TypingEffect.Type(">"), c)
    assertEquals(">", typing.text.value)
    assertFalse(c.canRun(TypingEffect.MoveScope(SearchScope.Favorites)))
    var moved: SearchScope? = null
    typing.moveScope = { moved = it }
    typing.perform(TypingEffect.MoveScope(SearchScope.Album("a")), c)
    assertEquals(SearchScope.Album("a"), moved)
    val wired = typing.context(library, Options(), null)
    assertTrue(wired.canRun(TypingEffect.MoveScope(SearchScope.Favorites)))
    assertFalse(wired.canRun(TypingEffect.Action("selectAll")))
    typing.runs = mapOf("selectAll" to {})
    assertTrue(typing.context(library, Options(), null).canRun(TypingEffect.Action("selectAll")))
  }

  /** Given the search moved on from the Library, then "Back to …" asks App's hook, and is greyed until App has one. */
  @Test
  fun `back to asks App`() = runTest {
    val typing = model()
    val before = typing.context(OpenSearch(SearchScope.Album("a"), SearchState()), Options(), null, back = SearchScope.Photos(), backName = "Library")
    assertEquals(SearchScope.Photos(), before.back)
    assertEquals("Library", before.backName)
    assertFalse(before.canRun(TypingEffect.Back))
    var asked = 0
    typing.back = { asked += 1 }
    val after = typing.context(OpenSearch(SearchScope.Album("a"), SearchState()), Options(), null)
    assertTrue(after.canRun(TypingEffect.Back))
    typing.perform(TypingEffect.Back, after)
    assertEquals(1, asked)
  }

  /**
   * Given a recent with Anna and a space's Pia, when it is tapped in the Family space, then it is translated as a move would be: what
   * the translation keeps is the search, and those it drops are said once.
   */
  @Test
  fun `a recent is translated to the scope`() = runTest {
    var state = SearchState()
    val typing = model()
    typing.change = { state = it(state) }
    val said = mutableListOf<Pair<Filters, SearchScope>>()
    typing.dropped = { f, s -> said += f to s }
    // As App wires it (21h, `SearchMoving`): the people translation of a move, with fixed filters kept, the Family space shown.
    typing.translate = { filters, into, isQuery -> filters.moved(null, into, isQuery, SearchSpaces(setOf("family")), keepsFixed = true) }
    val recent = SearchState()
      .togglePerson(PersonPick("person:anna", "Anna", "anna", "user-person"))
      .togglePerson(PersonPick("space-person:pia", "Pia", "pia", "space-person", "family"))
      .minRating(3)
    val family = OpenSearch(SearchScope.Space("family"), SearchState())
    typing.type("an")
    typing.perform(TypingEffect.Recall(SearchRecent.of(recent)), typing.context(family, Options(), null))
    assertEquals(listOf("pia"), state.filters.people.map { it.filterId })
    assertEquals(3, state.filters.minRating)
    assertEquals(listOf("Anna"), said.single().first.people.map { it.name })
    assertEquals(SearchScope.Space("family"), said.single().second)
    assertEquals("", typing.text.value)
  }

  /** Given a search that ends, then it is kept once; the same session changing on its page keeps nothing, and the field empties. */
  @Test
  fun `recents are kept when the search ends`() = runTest {
    val typing = model()
    val kept = mutableListOf<SearchRecents>()
    typing.keep = { kept += it }
    val dogs = OpenSearch(SearchScope.Photos(), SearchState().submit("dogs"))
    typing.follow(null, dogs)
    val changed = dogs.copy(state = dogs.state.favoritesOnly(true))
    typing.follow(dogs, changed)
    assertTrue(kept.isEmpty())
    typing.type("ca")
    typing.follow(changed, null)
    assertEquals(1, kept.size)
    assertEquals(SearchRecent.of(changed.state), kept[0].searches.first())
    assertEquals("", typing.text.value)
    typing.opened(SearchScope.Album("a"))
    assertEquals(listOf<SearchScope>(SearchScope.Album("a")), kept.last().opened)
    typing.clearRecents()
    assertTrue(kept.last().searches.isEmpty())
    assertTrue(typing.recents.value.searches.isEmpty())
    // Recents read later do not replace those recorded meanwhile.
    typing.restore(SearchRecents().record(SearchState().submit("old")))
    assertEquals(listOf<SearchScope>(SearchScope.Album("a")), typing.recents.value.opened)
  }

  /**
   * Given 12 photos selected, when Add to album… is run, then the album picker opens on them and the text that found the action goes;
   * picking an album asks App's hook with the photos; done, the picker closes. "New album…" keeps the name typed; the way back empties it.
   */
  @Test
  fun `pickers open on the photos acted on`() = runTest(UnconfinedTestDispatcher()) {
    val typing = model()
    val added = mutableListOf<String>()
    typing.acts = SearchActs(
      photos = { listOf(photo) },
      addToAlbum = { _, id -> added += id; SearchActOutcome("", true) },
      createAlbum = { _, _ -> SearchActOutcome("", true) },
    )
    typing.adds = { AddsTo.AlbumsAndSpaces }
    typing.selectionActions = { TypingAction.selection(emptyList()) }
    typing.type(">add")
    val c = typing.context(library, Options(), null, selected = 12, total = 400)
    assertTrue(c.canRun(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM)))
    assertFalse("no hook for spaces", c.canRun(TypingEffect.Subpanel(TypingSubpanel.PICK_SPACE)))
    typing.perform(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM), c)
    assertEquals(TypingSubpanel(TypingSubpanel.PICK_ALBUM, TypingTarget.Selection(12)), typing.panel.value)
    assertEquals("", typing.text.value)
    typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), typing.context(library, Options(), null, selected = 12))?.join()
    assertEquals(listOf("summer"), added)
    assertNull(typing.panel.value)

    typing.perform(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM), c)
    typing.type("Road")
    typing.perform(TypingEffect.Subpanel(TypingSubpanel.CREATE_ALBUM), c)
    assertEquals(TypingSubpanel.CREATE_ALBUM, typing.panel.value?.id)
    assertEquals("Road", typing.text.value)
    typing.perform(TypingEffect.ClosePanel, c)
    assertNull(typing.panel.value)
    assertEquals("", typing.text.value)
  }

  /** Given Create album and a name typed, then Return creates it and the keyboard stays until it is made; nothing else does. */
  @Test
  fun `return creates the named album and keeps the keyboard`() = runTest(UnconfinedTestDispatcher()) {
    val typing = model()
    val created = mutableListOf<String>()
    typing.acts = SearchActs(
      photos = { listOf(photo) },
      createAlbum = { _, name -> created += name; SearchActOutcome("", true) },
      addToAlbum = { _, _ -> SearchActOutcome("", true) },
    )
    typing.adds = { AddsTo.AlbumsAndSpaces }
    typing.selectionActions = { TypingAction.selection(emptyList()) }
    typing.perform(TypingEffect.Subpanel(TypingSubpanel.CREATE_ALBUM), typing.context(library, Options(), null, selected = 2))
    typing.type("Road trip")
    assertFalse("the keyboard stays until it is made", typing.returnKey(typing.context(library, Options(), null, selected = 2)))
    runCurrent()
    assertEquals(listOf("Road trip"), created)
    typing.closePanel()
    typing.type("dogs")
    var state = SearchState()
    typing.change = { state = it(state) }
    // A look-alike where the server has smart search (TypingSmartOffTest has the file name elsewhere).
    val smart = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true)
    assertTrue(typing.returnKey(typing.context(library, Options(), smart)))
    assertEquals(Query.Text("dogs"), state.query)
    typing.type("@zz")
    assertFalse("a prefix with nothing exact runs nothing", typing.returnKey(typing.context(library, Options(), null)))
  }

  /** The selection's actions run through App's runner by their entry's id; a results action through its own. */
  @Test
  fun `actions run by their ids`() = runTest {
    val typing = model()
    val ran = mutableListOf<String>()
    typing.runSelection = { ran += "selection $it" }
    typing.runs = mapOf("selectAll" to { ran += "selectAll" })
    typing.selectionActions = { TypingAction.selection(listOf(SelectionActionEntry("share", WidgetText.Key("share"), "Share"))) }
    val c = typing.context(library, Options(), null, selected = 3)
    assertTrue(c.canRun(TypingEffect.Action("selection:share")))
    typing.perform(TypingEffect.Action("selection:share"), c)
    typing.perform(TypingEffect.Action("selectAll"), c)
    assertEquals(listOf("selection share", "selectAll"), ran)
  }
}
