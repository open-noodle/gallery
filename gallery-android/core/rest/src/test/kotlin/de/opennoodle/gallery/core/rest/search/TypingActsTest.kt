package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Acting from the field (Android search spec 4.4, 11.1 B3, slice 21i; iOS `TypingActsTests`): each action runs through App's hooks. A
 * picker opens on the photos acted on; adding and creating run on them; the toast says how it went; done, the selection clears and
 * the search stays.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TypingActsTest {
  private val library = OpenSearch(SearchScope.Photos(), SearchState())
  private val refs = (1L..3L).map { AssetRef(RowKey(1, it), RemoteId(1, it)) }

  /** What App was asked. */
  private class App {
    val loaded = mutableListOf<TypingTarget>()
    val added = mutableListOf<Triple<List<AssetRef>, String, Boolean>>()
    val created = mutableListOf<Pair<List<AssetRef>, String>>()
    val said = mutableListOf<String>()
    val asked = mutableListOf<Int>()
    var cleared = 0
    var answer = SearchActOutcome("Added to Summer 2024", isDone = true)
    var agrees = true
  }

  private fun TestScope.typing(app: App, photos: List<AssetRef> = refs, spaces: Boolean = true, missing: (Int) -> String? = { null }) =
    TypingModel(backgroundScope).apply {
      lists = kotlinx.coroutines.flow.flowOf(
        listOf(
          SearchScopeEntry(SearchScope.Album("summer"), "Summer 2024", 388, canAdd = true),
          SearchScopeEntry(SearchScope.Space("family"), "Family", 20, canAdd = true),
        ),
      )
      open()
      acts = SearchActs(
        photos = { target -> app.loaded += target; photos },
        addToAlbum = { p, id -> app.added += Triple(p, id, false); app.answer },
        addToSpace = if (spaces) ({ p, id -> app.added += Triple(p, id, true); app.answer }) else null,
        createAlbum = { p, name -> app.created += p to name; SearchActOutcome("Created “$name”", true) },
        ask = { n -> app.asked += n; app.agrees },
        say = { app.said += it },
        missing = missing,
        done = { app.cleared += 1 },
      )
      adds = { AddsTo.AlbumsAndSpaces }
      selectionActions = { TypingAction.selection(emptyList()) }
      actions = TypingAction.standard
    }

  /**
   * Given 12 photos selected, when Add to album… is run and Summer 2024 picked, then the selection's photos go there through App's
   * hook, the toast says so, the picker closes, the selection clears and the keyboard goes; the search stays.
   */
  @Test
  fun `adding to an album runs through the hook`() = runTest(UnconfinedTestDispatcher()) {
    val app = App()
    val typing = typing(app)
    var finished = 0
    backgroundScope.launch { typing.finished.collect { finished += 1 } }
    typing.type(">add")
    val c = typing.context(library, Options(), null, selected = 12, total = 400)
    typing.perform(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM), c)
    assertEquals(TypingSubpanel(TypingSubpanel.PICK_ALBUM, TypingTarget.Selection(12)), typing.panel.value)
    assertEquals("", typing.text.value)
    val inPanel = typing.context(library, Options(), null, selected = 12, total = 400)
    assertTrue(typing.sections(inPanel).flatMap { it.items }.any { it.primary == TypingEffect.AddTo(SearchScope.Album("summer")) })
    typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), inPanel)?.join()
    assertEquals(listOf<TypingTarget>(TypingTarget.Selection(12)), app.loaded)
    assertEquals(listOf(Triple(refs, "summer", false)), app.added)
    assertEquals(listOf("Added to Summer 2024"), app.said)
    assertNull(typing.panel.value)
    assertEquals(1, app.cleared)
    assertEquals(1, finished)
    assertFalse(typing.isActing.value)
  }

  /** Given an add that fails part-way, then the toast says so, and the picker and the selection stay, to try again. */
  @Test
  fun `a part-way failure keeps everything`() = runTest(UnconfinedTestDispatcher()) {
    val app = App().apply { answer = SearchActOutcome("Could not add 1", isDone = false) }
    val typing = typing(app)
    val c = typing.context(library, Options(), null, selected = 3, total = 400)
    typing.perform(TypingEffect.Subpanel(TypingSubpanel.PICK_SPACE), c)
    typing.perform(TypingEffect.AddTo(SearchScope.Space("family")), c)?.join()
    assertEquals(listOf(Triple(refs, "family", true)), app.added)
    assertEquals(listOf("Could not add 1"), app.said)
    assertEquals(TypingSubpanel.PICK_SPACE, typing.panel.value?.id)
    assertEquals(0, app.cleared)
  }

  /**
   * Given 5 selected of which 2 can't be read any more, then the 3 are added and the toast says the 2 were not; given none that can be
   * read, nothing is asked of the server and the toast says so: nothing is skipped in silence.
   */
  @Test
  fun `unread photos are said`() = runTest(UnconfinedTestDispatcher()) {
    val app = App()
    val typing = typing(app, missing = { "$it not read" })
    val c = typing.context(library, Options(), null, selected = 5, total = 400)
    typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), c)?.join()
    assertEquals(3, app.added.single().first.size)
    assertEquals(listOf("Added to Summer 2024. 2 not read"), app.said)
    val none = typing(app, photos = emptyList(), missing = { "$it not read" })
    none.perform(TypingEffect.AddTo(SearchScope.Album("summer")), none.context(library, Options(), null, selected = 5))?.join()
    assertEquals(1, app.added.size)
    assertEquals("5 not read", app.said.last())
  }

  /**
   * Given nothing selected and 6,000 results, when "Add all" picks an album, then App asks first; declined, nothing is read or added and
   * the picker stays; agreed, every result is read and added, and no selection is cleared.
   */
  @Test
  fun `adding all asks above five thousand`() = runTest(UnconfinedTestDispatcher()) {
    val app = App().apply { agrees = false }
    val typing = typing(app)
    val c = typing.context(library, Options(), null, selected = 0, total = 6_000)
    val addAll = typing.sections(c.copy()).flatMap { it.items }.firstOrNull { it.id == "action-addAllToAlbum" }
    typing.type(">")
    val listed = typing.sections(typing.context(library, Options(), null, selected = 0, total = 6_000)).flatMap { it.items }
    val row = listed.first { it.id == "action-addAllToAlbum" }
    assertNull("not before typing", addAll)
    assertEquals(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM), row.primary)
    typing.perform(row.primary!!, c)
    assertEquals(TypingTarget.Results(6_000), typing.panel.value?.target)
    typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), c)?.join()
    assertEquals(listOf(6_000), app.asked)
    assertTrue(app.loaded.isEmpty() && app.added.isEmpty())
    assertNotNull(typing.panel.value)
    app.agrees = true
    typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), c)?.join()
    assertEquals(listOf<TypingTarget>(TypingTarget.Results(6_000)), app.loaded)
    assertEquals(1, app.added.size)
    assertEquals(0, app.cleared)
    assertNull(typing.panel.value)
  }

  /** Given 400 results, then the results don't go to a space: the album picker lists albums only; 4,999 are not asked about. */
  @Test
  fun `results go to albums and are asked about only above five thousand`() = runTest(UnconfinedTestDispatcher()) {
    val app = App()
    val typing = typing(app)
    val c = typing.context(library, Options(), null, selected = 0, total = 5_000)
    typing.perform(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM), c)
    typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), c)?.join()
    assertTrue(app.asked.isEmpty())
    assertFalse(c.canAdd(SearchScopeEntry(SearchScope.Space("family"), "Family", 20, canAdd = true)))
  }

  /**
   * "New album from these N" (B3): with nothing selected it opens the new album's name on the results; Return creates it with every
   * result through Create album's hook, the field empties and the picker closes. With no results it is greyed.
   */
  @Test
  fun `a new album from the results is created through create album`() = runTest(UnconfinedTestDispatcher()) {
    val app = App()
    val typing = typing(app)
    typing.type(">new")
    val c = typing.context(library, Options(), null, selected = 0, total = 12)
    val row = typing.sections(c).flatMap { it.items }.first { it.id == "action-newAlbumFromResults" }
    assertFalse(row.isGreyed)
    typing.perform(row.primary!!, c)
    assertEquals(TypingSubpanel(TypingSubpanel.CREATE_ALBUM, TypingTarget.Results(12)), typing.panel.value)
    typing.type("Kyoto")
    assertFalse("the keyboard stays until it is made", typing.returnKey(typing.context(library, Options(), null, selected = 0, total = 12)))
    runCurrent()
    assertEquals(listOf(refs to "Kyoto"), app.created)
    assertEquals(listOf<TypingTarget>(TypingTarget.Results(12)), app.loaded)
    assertEquals(listOf("Created “Kyoto”"), app.said)
    assertNull(typing.panel.value)
    assertEquals("", typing.text.value)
    typing.type(">new")
    val empty = typing.sections(typing.context(library, Options(), null, selected = 0, total = 0)).flatMap { it.items }
    assertTrue(empty.first { it.id == "action-newAlbumFromResults" }.isGreyed)
    typing.type(">")
    val all = typing.sections(typing.context(library, Options(), null, selected = 0, total = 0)).flatMap { it.items }
    assertTrue(all.first { it.id == "action-addAllToAlbum" }.isGreyed)
  }

  /** Given App with no way to add to spaces, then the space picker is not runnable; without the photos' reader, no picker is. */
  @Test
  fun `pickers need their hooks`() = runTest(UnconfinedTestDispatcher()) {
    val app = App()
    val typing = typing(app, spaces = false)
    val c = typing.context(library, Options(), null, selected = 2, total = 400)
    assertTrue(c.canRun(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM)))
    assertFalse(c.canRun(TypingEffect.Subpanel(TypingSubpanel.PICK_SPACE)))
    assertTrue(c.canRun(TypingEffect.AddTo(SearchScope.Album("summer"))))
    assertFalse(c.canRun(TypingEffect.AddTo(SearchScope.Space("family"))))
    typing.acts = SearchActs(addToAlbum = { _, _ -> app.answer }, createAlbum = { _, _ -> app.answer })
    val none = typing.context(library, Options(), null, selected = 2, total = 400)
    assertFalse(none.canRun(TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM)))
    assertFalse(none.canRun(TypingEffect.Create("x")))
  }

  /** Given an add on its way, then another add and Return wait: one at a time. */
  @Test
  fun `one add at a time`() = runTest(UnconfinedTestDispatcher()) {
    val app = App()
    val hold = CompletableDeferred<Unit>()
    val typing = typing(app)
    typing.acts = SearchActs(photos = { hold.await(); refs }, addToAlbum = { p, id -> app.added += Triple(p, id, false); app.answer }, say = { app.said += it })
    val c = typing.context(library, Options(), null, selected = 3)
    val first = typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), c)
    assertTrue(typing.isActing.value)
    assertNull(typing.perform(TypingEffect.AddTo(SearchScope.Album("summer")), c))
    hold.complete(Unit)
    first?.join()
    assertEquals(1, app.added.size)
    assertFalse(typing.isActing.value)
  }

  /** The selection bar's Search asks typing to open; the field says when it did. */
  @Test
  fun `typing can be asked to open`() = runTest(UnconfinedTestDispatcher()) {
    val typing = TypingModel(backgroundScope)
    typing.want()
    assertTrue(typing.wanted.first())
    typing.opened()
    assertFalse(typing.wanted.value)
  }

  // ---- Entry points (4.5, D14)

  /** Similar photos: that photo, Photos only, by relevance; two tokens. A tag: that tag alone. A day: When on that day. */
  @Test
  fun `entry points start the library with what they name`() {
    val spaces = SearchSpaces(emptySet())
    val similar = SearchStart.similar("p1")
    assertEquals(Query.SimilarTo("p1"), similar.state.query)
    assertEquals(MediaFilter.Photos, similar.state.filters.media)
    assertEquals(SearchOrder.Relevance, similar.state.order)
    assertEquals(2, similar.state.tokens(SearchScope.Photos()).size + 1)
    assertEquals(Filters(tags = listOf(TagPick("t1", "Kyoto"))), SearchStart.tag("t1", "Kyoto").into(SearchScope.Photos(), spaces)?.kept)
    val day = LocalDate.of(2024, 6, 2)
    assertEquals(DateFilter.Custom(day.toEpochDay(), day.toEpochDay()), SearchStart.day(day).state.filters.date)
  }

  /**
   * A person page's Search: the Library with that person, as a `person:` token where spaces are in the timeline. A space's person whose
   * space is shown there goes as `space-person:`; one whose space is not opens nothing.
   */
  @Test
  fun `a person's search takes them into the library, or opens nothing`() {
    val shown = SearchSpaces(setOf("s1"))
    val own = SearchStart.person(SearchScope.PersonalPerson("p1", "Anna")).into(SearchScope.Photos(), shown)
    assertEquals(listOf("person:p1"), own?.kept?.people?.map { it.filterId })
    val inShown = SearchStart.person(SearchScope.SpacePerson("s1", "sp1", "Ben")).into(SearchScope.Photos(), shown)
    assertEquals(listOf("space-person:sp1"), inShown?.kept?.people?.map { it.filterId })
    assertNull(SearchStart.person(SearchScope.SpacePerson("s2", "sp2", "Cleo")).into(SearchScope.Photos(), shown))
  }

  /** "Add all" reads every result: each month of a browse, each page of a text search, each photo once. */
  @Test
  fun `every result is read for add all`() = runTest(UnconfinedTestDispatcher()) {
    fun hit(id: String) = SearchHit(id, null, false, null, false, null, null, null, null, null)
    val server = object : SearchServer by NoServer {
      override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) =
        if (month == "2024-01-01") listOf(hit("a"), hit("b")) else listOf(hit("b"), hit("c"))
      override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) =
        SearchPage(listOf(hit("p$page")), if (page < 3) page + 1 else null)
    }
    val core = SearchCore(SearchScope.Photos(), server, backgroundScope)
    val browse = Results(source = ResultsSource.Timeline, buckets = listOf(SearchBucket("2024-01-01", 2), SearchBucket("2024-02-01", 2)), params = SearchParams())
    assertEquals(listOf("a", "b", "c"), core.all(browse)?.map { it.id })
    val text = Results(source = ResultsSource.Smart, hits = listOf(hit("p1")), nextPage = 2, params = SearchParams())
    assertEquals(listOf("p1", "p2", "p3"), core.all(text)?.map { it.id })
    assertNull(core.all(Results(loading = true)))
  }

  private object NoServer : SearchServer {
    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>) = OptionsPart()
    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean) = emptyList<SearchBucket>()
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }
}
