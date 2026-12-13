package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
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
 * A search whose request failed, end to end across the real seams: the navigation's [SearchSession], the engine over a server whose
 * `/search/smart` fails, the title's count, the Filters page and a picker. None of them says "Searching…" once the answer failed:
 * the count says the search failed, the Filters page's button reads Show and closes, and the picker says the same as the count.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchFailedFlowTest {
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
   * Given the Library searched for "bike" and `/search/smart` failing, when the answer has failed, then the count reads "Couldn't
   * search"; when the Filters page opens, then its button reads "Show" and closes it; when the Places picker opens, then its subtitle
   * reads "Couldn't search"; nowhere "Searching…".
   */
  @Test
  fun `a failed search says so in the count, the Filters page and a picker, never Searching`() {
    val server = LibraryServer(answers = false)
    val settings = Settings()
    val pages = PageTimelines(Port, work)
    val session = SearchSession(work, pages, open = { scope, state, warmed, inside ->
      SearchModel(scope, server, inside, state, settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), beside = TimelineScope.Other("library", "lib"), warmed = warmed)
    })
    val page = PageSearch.photosRoot
    pages.of(page).open(TimelineScope.Other("library", "lib"))
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme {
            val model by session.model.collectAsStateWithLifecycle()
            model?.let { open ->
              Box(Modifier.fillMaxSize()) {
                Column { SearchCount(open, null) }
                SearchControls(open, {})
              }
            }
          }
        }
      }
    }
    compose.runOnIdle { session.follow(SearchAt(Tab.Photos, 0, page, PageSearch.encode(SearchScope.Photos()))) }
    compose.waitUntil(5_000) { session.model.value?.index?.value != null }
    val model = session.model.value!!
    compose.runOnIdle { model.update { it.submit("bike") } }
    compose.waitUntil(5_000) { model.answer.value == Answer.Failed }
    assertTrue("the server was asked", server.smartAsked.contains("bike"))
    fun searching() = compose.onAllNodes(hasText("Searching…")).fetchSemanticsNodes().isNotEmpty()

    compose.onNodeWithTag("search-count").assertTextEquals("Couldn't search")
    assertTrue("no Searching… in the count", !searching())

    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("filters-show").assertTextEquals("Show")
    assertTrue("no Searching… on the Filters page", !searching())
    compose.onNodeWithTag("filters-show").performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("filters-page")).fetchSemanticsNodes().isEmpty() }

    compose.onNodeWithTag("quick-places").performClick()
    compose.onNodeWithTag("picker-places").assertExists()
    compose.waitForIdle()
    assertTrue("the picker says the search failed", compose.onAllNodes(hasText("Couldn't search")).fetchSemanticsNodes().size >= 2)
    assertTrue("no Searching… in the picker", !searching())
    assertEquals(Answer.Failed, model.answer.value)
  }

  /** Given a search that failed while the server was away, when the server is back, then it is asked again without Retry. */
  @Test
  fun `a search that failed while the server was away is asked again once it is back`() {
    val server = LibraryServer(answers = false)
    val online = MutableStateFlow(true)
    val model = SearchModel(SearchScope.Photos(), server, work, SearchState(), Settings(), "me", online, today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))
    model.update { it.submit("bike") }
    compose.waitUntil(5_000) { model.answer.value == Answer.Failed }
    online.value = false
    compose.waitUntil(5_000) { model.answer.value == Answer.Offline }
    server.answers = true
    val asked = server.smartAsked.size
    online.value = true
    compose.waitUntil(5_000) { server.smartAsked.size > asked && model.answer.value != Answer.Failed }
    model.close()
  }
}
