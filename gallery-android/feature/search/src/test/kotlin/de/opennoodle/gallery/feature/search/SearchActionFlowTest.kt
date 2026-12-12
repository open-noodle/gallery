package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.AddsTo
import de.opennoodle.gallery.core.rest.search.SearchActOutcome
import de.opennoodle.gallery.core.rest.search.SearchActs
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchScopeEntry
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.TypingTarget
import de.opennoodle.gallery.core.rest.search.selection
import de.opennoodle.gallery.core.rest.search.standard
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
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Slice 21i end to end, across the real seams below App: the navigation's search of the Library ([SearchSession]) in the page's own
 * timeline ([PageTimelines]), a real [Selection] of that page, the engine over a server that narrows as Gallery's does, the field, the
 * selection bar's place above it and the typing panel, with typing's acts wired as App wires them (`SearchActions.kt`), down to a
 * fake of the collections' create, which records what it was asked.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchActionFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = work.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  /** The Library's own three photos. */
  private class Library : TimelineSource {
    override val scope = TimelineScope.Other("library", "lib")
    override val capabilities = setOf(TimelineCapability.Days)
    override val state: StateFlow<TimelineState> =
      MutableStateFlow(TimelineState.Ready(IndexSnapshot(1, 3, null, longArrayOf(1, 2, 3), IntArray(3), IntArray(3), IntArray(3), intArrayOf(0))))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  private object Port : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = Library()
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private class World(val work: CoroutineScope) {
    val server = LibraryServer()
    val settings = Settings()
    val pages = PageTimelines(Port, work)
    val page = PageSearch.photosRoot
    val timeline = pages.of(page).open(TimelineScope.Other("library", "lib"))!!
    val selection = Selection(work, timeline, null)
    val created = CopyOnWriteArrayList<Pair<String, List<AssetRef>>>()
    val typing = TypingModel(work).apply {
      lists = flowOf(listOf(SearchScopeEntry(SearchScope.Album("a1", "Summer 2024"), "Summer 2024", 388, canAdd = true)))
      actions = TypingAction.standard
      selectionActions = { TypingAction.selection(emptyList()) }
      adds = { AddsTo.AlbumsOnly }
    }
    val session = SearchSession(
      work, pages,
      open = { scope, state, warmed, inside ->
        SearchModel(scope, server, inside, state, settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), beside = TimelineScope.Other("library", "lib"), warmed = warmed)
      },
      typing = typing, clearSelection = { selection.clear() },
    ).also { session ->
      // As App wires them: the selection's photos, a create through the collections, the session's toast, the bar's clearing.
      typing.acts = SearchActs(
        photos = { target -> if (target is TypingTarget.Selection) selection.state.value.facts.map { it.ref } else emptyList() },
        addToAlbum = { _, _ -> SearchActOutcome("Added", true) },
        createAlbum = { photos, name -> created += name to photos; SearchActOutcome("Created “$name”", true) },
        ask = session::ask, say = session::say, done = { selection.clear() },
      )
    }
    val at = SearchAt(Tab.Photos, 0, page, PageSearch.encode(SearchScope.Photos()))

    /** Opens the Library's search and asks for the oldest first: something asked, so its results show (A11). */
    fun searchOldest() {
      session.follow(at)
      session.model.value!!.update { it.order(de.opennoodle.gallery.core.rest.search.SearchOrder.Oldest) }
    }

    fun rows() = (timeline.state.value as? TimelineState.Ready)?.snapshot
  }

  private fun show(world: World) = compose.setContent {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme {
          val model by world.session.model.collectAsStateWithLifecycle()
          val selected by world.selection.state.collectAsStateWithLifecycle()
          val asking by world.session.asking.collectAsStateWithLifecycle()
          Box(Modifier.fillMaxSize()) {
            model?.let {
              SearchControls(
                it, {}, selected = selected.size, typing = world.typing, said = world.session.said, asking = asking,
                // The bar App lends: its Search item opens typing with the selection kept.
                selectionBar = { TextButton({ world.typing.want() }, Modifier.testTag("selection-search")) { Text("Search") } },
              )
            }
          }
        }
      }
    }
  }

  private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

  /**
   * Given a Library search showing its 40 results and 12 of them selected, when the selection bar's Search is tapped, then typing opens
   * at once with "12 selected" and its actions; Add to album… turns the panel into "‹ Add 12 photos to"; "trip" typed offers New album
   * “trip”, and Return creates it with the 12 photos through Create album's hook; the toast says so, the selection clears, the panel
   * closes and the search stays.
   */
  @Test
  fun `twelve selected among results go into a new album typed from the field`() {
    val world = World(work)
    show(world)
    compose.waitUntil(5_000) { world.rows()?.size == 3 }
    // The oldest first: something asked, so the results stand in the page's grid (A11).
    compose.runOnIdle { world.searchOldest() }
    compose.waitUntil(5_000) { world.rows()?.size == 40 }
    // The month read, not its stand-ins: the photos' facts are there to act on.
    compose.waitUntil(5_000) { world.rows()!!.let { rows -> (0 until 12).all { rows.key(it).high != ResultsIndex.STAND_IN } } }
    val model = world.session.model.value!!

    // 12 of the results selected: the bar stands above the field, which reads "Search or act on 12".
    compose.runOnIdle { world.selection.set(world.rows()!!, 0 until 12, true) }
    compose.waitUntil(5_000) { world.selection.state.value.isComplete && world.selection.state.value.size == 12 }
    compose.waitUntil(5_000) { exists("selection-search") }
    compose.onNode(hasText("Search or act on 12")).assertExists()

    compose.onNodeWithTag("selection-search").performClick()
    compose.waitUntil(5_000) { exists("search-typing") }
    compose.onNode(hasText("12 selected")).assertExists()
    compose.onNodeWithTag("typing-action-addToAlbum").performClick()
    compose.waitUntil(5_000) { exists("search-panel-back") }
    compose.onNode(hasText("Add 12 photos to", substring = true)).assertExists()

    compose.onNodeWithTag("search-field").performTextInput("trip")
    compose.waitUntil(5_000) { exists("typing-newAlbum") }
    compose.onNode(hasText("New album “trip”", substring = true)).assertExists()
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { world.created.isNotEmpty() }
    val (name, photos) = world.created.single()
    assertEquals("trip", name)
    assertEquals(12, photos.size)

    compose.waitUntil(5_000) { world.selection.state.value.isEmpty }
    compose.waitUntil(5_000) { exists("search-panel-back").not() }
    compose.onNode(hasText("Created “trip”")).assertExists()
    assertTrue("the search stays", world.session.model.value === model)
    assertEquals("", world.typing.text.value)
  }

  /**
   * Given photos selected on the page before the search opened, then its own photos stay with them while nothing is asked, the search
   * shows results once a filter is set, and the selection survives the search's end. One made among results is cleared at the end.
   */
  @Test
  fun `a selection made before the search keeps the page's photos, one made among results goes with them`() {
    val world = World(work)
    show(world)
    compose.waitUntil(5_000) { world.rows()?.size == 3 }
    compose.runOnIdle { world.selection.set(world.rows()!!, 0 until 2, true) }
    compose.waitUntil(5_000) { world.selection.state.value.size == 2 }

    compose.runOnIdle { world.session.follow(world.at) }
    val model = compose.runOnIdle { world.session.model.value }
    assertNotNull(model)
    compose.waitUntil(5_000) { model!!.index.value != null }
    compose.waitForIdle()
    assertEquals("the page's own photos stay", 3, world.rows()?.size)
    compose.runOnIdle { world.session.follow(null) }
    compose.waitForIdle()
    assertEquals("it survives the end", 2, world.selection.state.value.size)

    // A filter asks for results: the page's photos give way to them.
    compose.runOnIdle { world.session.follow(world.at) }
    val again = compose.runOnIdle { world.session.model.value }!!
    compose.runOnIdle { again.update { it.place(de.opennoodle.gallery.core.rest.search.PlacePick("Japan", city = "Kyoto")) } }
    compose.waitUntil(5_000) { world.rows()?.size == 2 }
    compose.runOnIdle { world.session.follow(null) }
    compose.waitUntil(5_000) { world.rows()?.size == 3 }

    // Among results: cleared when the search ends.
    compose.runOnIdle { world.selection.clear() }
    compose.runOnIdle { world.searchOldest() }
    compose.waitUntil(5_000) { world.rows()?.size == 40 }
    compose.runOnIdle { world.selection.set(world.rows()!!, 0 until 5, true) }
    compose.waitUntil(5_000) { world.selection.state.value.size == 5 }
    compose.runOnIdle { world.session.follow(null) }
    compose.waitUntil(5_000) { world.rows()?.size == 3 }
    compose.waitForIdle()
    assertTrue(world.selection.state.value.isEmpty)
    assertEquals("cleared, not told as vanished", 0, world.selection.state.value.vanished)
  }
}
