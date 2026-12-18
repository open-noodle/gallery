package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchScopeEntry
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Search's moves between scopes end to end, across the real seams below the screen: the navigation as App keeps it (each change followed by
 * [SearchMoving.follow], as `MainViewModel.navigate` does), the session following its search, typing's `/` rows wired by
 * [SearchMoving.wire], the field, the panel and the toasts, and a server that refuses what Gallery refuses beside a space. Anna and Pia
 * are picked from `@` in the Library; `/` opens the Trip album, where Anna goes by bare id and Pia by her token; `/` opens Pia's space,
 * where Anna is dropped and said to be, and Pia goes alone as the space's bare id; Back twice brings each page its own search, the
 * Library's request as it was. Then, from an album of the Albums tab, `/` → Library keeps that tab's page, and "Back to Trip" reopens it.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchScopeFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun end() {
    work.cancel()
    main.cancel()
  }

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  /** Each page's own photo, one, so that no answer is mistaken for it. */
  private class Own(name: String) : TimelineSource {
    override val scope = TimelineScope.Other(name, name)
    override val capabilities = setOf(TimelineCapability.Days)
    override val state: StateFlow<TimelineState> =
      MutableStateFlow(TimelineState.Ready(IndexSnapshot(1, 1, null, longArrayOf(1), IntArray(1), IntArray(1), IntArray(1), intArrayOf(0))))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  private object Port : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = Own((scope as TimelineScope.Other).kind)
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private val trip = RemoteId(0x77, 1)
  private val family = RemoteId(0x77, 2)

  @Test
  fun `the filters move into an album and a space and back, and the Library jump keeps another tab's page`() {
    assertEquals(PIA_SPACE, "$family")
    val server = LibraryServer()
    val settings = Settings()
    val pages = PageTimelines(Port, work)
    val typing = TypingModel(work).apply {
      lists = flowOf(listOf(SearchScopeEntry(SearchScope.Album("$trip", "Trip"), "Trip", 12), SearchScopeEntry(SearchScope.Space("$family", "Family"), "Family", 30)))
    }
    val nav = MutableStateFlow(Navigation())
    lateinit var moving: SearchMoving
    // As MainViewModel does it: the change, then the search following it, and the whole kept as saved state is.
    val navigate: ((Navigation) -> Navigation) -> Unit = { change ->
      val before = nav.value
      nav.value = Json.decodeFromString<Navigation>(Json.encodeToString(moving.follow(before, change(before))))
    }
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, server, inside, state, settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), beside = TimelineScope.Other("p", "p"), warmed = warmed)
      },
      save = { state -> main.launch { navigate { it.searched { at -> at.copy(state = state) } } } },
      typing = typing,
    )
    moving = SearchMoving(
      session, navigate,
      scopeOf = { PageSearch.scopeOf(it, Tab.Photos, LibraryView.Both, "me") },
      library = { SearchScope.Photos() },
      libraryAnchor = { null },
      spaces = { SearchSpaces(setOf("$family")) },
    ).also { it.wire(typing) }
    main.launch { nav.map { it.search }.distinctUntilChanged().collect(session::follow) }
    // Every page this test opens: the Photos tab's first page, then pages 0 to 3, each with its own photos.
    val timelines = (listOf(Page.rootOf(Tab.Photos)) + (0..3)).associateWith { pages.of(it).open(TimelineScope.Other("page$it", "page$it"))!! }
    // Each page's grid, drawn: it follows what its page shows.
    for (timeline in timelines.values) work.launch { timeline.state.collect {} }
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme {
            val model by session.model.collectAsStateWithLifecycle()
            Box(Modifier.fillMaxSize()) { model?.let { SearchControls(it, {}, typing = typing, dropped = session.dropped) } }
          }
        }
      }
    }
    fun rows(page: Int) = (timelines.getValue(page).state.value as? TimelineState.Ready)?.snapshot?.size
    fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    fun type(text: String) {
      compose.onNodeWithTag("search-field").performClick()
      compose.onNodeWithTag("search-field").performTextReplacement(text)
      compose.waitUntil(5_000) { typing.text.value == text }
    }
    fun pick(text: String, row: String) {
      type(text)
      compose.waitUntil(5_000) { exists("typing-$row") }
      compose.onNodeWithTag("typing-$row").performClick()
    }
    /** The last request for results: what the page's grid asked. */
    fun asked(): SearchParams = server.asked.last()
    fun said(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    val root = Page.rootOf(Tab.Photos)

    // The Library, with Anna and Pia picked from `@`: tokens, and Pia only because her space is shown in the timeline.
    compose.runOnIdle { navigate { PageSearch.start(it, Policy(), LibraryView.Both, "me") } }
    compose.waitUntil(5_000) { session.model.value?.options?.value?.people != null }
    pick("@anna", "people:person:a1")
    compose.waitUntil(5_000) { session.model.value?.options?.value?.people != null }
    pick("@pia", "people:space-person:p1")
    compose.waitUntil(5_000) { rows(root) == 3 }
    assertEquals(listOf("person:a1", "space-person:p1"), asked().personIds)
    assertEquals(true, asked().withSharedSpaces)
    val library = asked()

    // `/` → Trip: the album's page is pushed and the search moves there. Anna by her bare id, Pia by her token; nothing dropped.
    pick("/", "scope-album:$trip")
    compose.waitUntil(5_000) { nav.value.search?.page == 0 }
    assertEquals(listOf<Route>(Route.Album(trip)), nav.value.pages.map { it.route })
    compose.waitUntil(5_000) { rows(0) == 3 }
    assertEquals(listOf("a1", "space-person:p1"), asked().personIds)
    assertEquals("$trip", asked().albumId)
    compose.onNodeWithTag("search-scope").assertExists()
    assertEquals("the field empties and the keyboard goes", "", typing.text.value)

    // `/` → Family: Anna, the viewer's own, is dropped and said to be; Pia goes as the space's bare id, with nothing beside her.
    pick("/", "scope-space:$family")
    compose.waitUntil(5_000) { nav.value.search?.page == 1 }
    said("Anna isn't in this space")
    compose.waitUntil(5_000) { rows(1) == 8 }
    assertEquals("$family", asked().spaceId)
    assertEquals(listOf("p1"), asked().spacePersonIds)
    assertNull(asked().personIds)

    // Back, as the page's own back: the album again, Anna back by bare id, Pia by her token.
    compose.runOnIdle { navigate { it.back()!! } }
    compose.waitUntil(5_000) { nav.value.search?.page == 0 && rows(0) == 3 }
    assertEquals(listOf("space-person:p1", "a1"), asked().personIds)
    // And the Library, with its very request.
    compose.runOnIdle { navigate { it.back()!! } }
    compose.waitUntil(5_000) { nav.value.search?.page == root && rows(root) == 3 }
    assertEquals(emptyList<Page>(), nav.value.pages)
    assertEquals(library.copy(personIds = asked().personIds), asked())
    assertEquals(setOf("person:a1", "space-person:p1"), asked().personIds!!.toSet())
    compose.runOnIdle { navigate { it.search(null, Policy()) } }
    compose.waitUntil(5_000) { session.model.value == null }

    // From the Trip album of the Albums tab: `/` → Library keeps the album's page; "Back to Trip" reopens it with the search.
    compose.runOnIdle { navigate { it.select(Tab.Albums, Policy()).push(Route.Album(trip)) } }
    val album = nav.value.pages.single()
    compose.runOnIdle { navigate { PageSearch.start(it, Policy(), LibraryView.Both, "me") } }
    compose.waitUntil(5_000) { session.model.value?.scope == SearchScope.Album("$trip") }
    pick("/", "scope-library")
    compose.waitUntil(5_000) { nav.value.tab == Tab.Photos }
    assertEquals(emptyList<Page>(), nav.value.pages)
    assertEquals(listOf(album), nav.value.search!!.trail.single().pages)
    compose.waitUntil(5_000) { session.model.value?.scope == SearchScope.Photos() }
    type("/")
    compose.waitUntil(5_000) { exists("typing-scope-back") }
    compose.onNode(hasText("Back to Trip") and hasAnyAncestor(hasTestTag("typing-scope-back")), useUnmergedTree = true).assertExists()
    compose.onNodeWithTag("typing-scope-back").performClick()
    compose.waitUntil(5_000) { nav.value.tab == Tab.Albums }
    assertEquals(listOf(album), nav.value.pages)
    assertEquals(SearchScope.Album("$trip"), session.model.value?.scope)
  }
}
