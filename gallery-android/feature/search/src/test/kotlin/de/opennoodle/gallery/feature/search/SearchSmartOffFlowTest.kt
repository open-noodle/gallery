package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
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
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.SearchScope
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
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Typed text on a server whose smart search is off (`/server/features` `smartSearch: false`, `/search/smart` answering 400), end to
 * end across the real seams: the navigation's [SearchSession] with its typing, the engine over the server, the field and the typing
 * panel. "bike" offers no look-alike but the file name; Return runs it, the file name filter is set, and smart search is never asked.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchSmartOffFlowTest {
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

  /**
   * Given the Library searched on a server without smart search, when "bike" is typed, then no row offers photos that look like it and
   * one offers file names containing it; when Return is pressed, then the file name filter is "bike", there is no text query, the grid
   * is asked for that file name, and `/search/smart` is never asked.
   */
  @Test
  fun `without smart search typed text searches file names and never asks smart search`() {
    val server = LibraryServer(smartSearch = false)
    val settings = Settings()
    val pages = PageTimelines(Port, work)
    val typing = TypingModel(work)
    val session = SearchSession(work, pages, open = { scope, state, warmed, inside ->
      SearchModel(scope, server, inside, state, settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), beside = TimelineScope.Other("library", "lib"), warmed = warmed)
    }, typing = typing)
    val page = PageSearch.photosRoot
    pages.of(page).open(TimelineScope.Other("library", "lib"))
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme {
            val model by session.model.collectAsStateWithLifecycle()
            Box(Modifier.fillMaxSize()) { model?.let { SearchControls(it, {}, typing = session.typing) } }
          }
        }
      }
    }
    fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    compose.runOnIdle { session.follow(SearchAt(Tab.Photos, 0, page, PageSearch.encode(SearchScope.Photos()))) }
    compose.waitUntil(5_000) { session.model.value?.core?.capabilities?.value != null }
    val model = session.model.value!!

    compose.onNodeWithTag("search-field").performClick()
    compose.onNodeWithTag("search-field").performTextInput("bike")
    compose.waitUntil(5_000) { exists("typing-fileName") }
    assertTrue("no look-alike", compose.onAllNodes(hasTestTag("typing-smart")).fetchSemanticsNodes().isEmpty())
    assertTrue(compose.onAllNodes(hasText("File names containing “bike”")).fetchSemanticsNodes().isNotEmpty())

    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { model.state.value.filters.text.fileName == "bike" }
    assertEquals(Query.None, model.state.value.query)
    compose.waitUntil(5_000) { server.asked.any { it.originalFileName == "bike" } }
    assertEquals("smart search is never asked", emptyList<String?>(), server.smartAsked.toList())
  }
}
