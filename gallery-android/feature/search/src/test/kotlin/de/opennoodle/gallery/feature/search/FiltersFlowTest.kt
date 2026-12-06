package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.unit.dp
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Slices 21e and 21f end to end, across the real seams below the screen: the navigation's search on an album page ([SearchSession]),
 * the page's timeline ([PageTimelines]) that its grid draws, the engine over a server that narrows as Gallery's does, the quick bar's
 * Filters button, the Filters page and its widgets, and the settings the layout is kept in.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class FiltersFlowTest {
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

  /** The album's own five photos. */
  private class Album : TimelineSource {
    override val scope = TimelineScope.Other("album", "al")
    override val capabilities = setOf(TimelineCapability.Days)
    override val state: StateFlow<TimelineState> =
      MutableStateFlow(TimelineState.Ready(IndexSnapshot(1, 5, null, longArrayOf(1, 2, 3, 4, 5), IntArray(5), IntArray(5), IntArray(5), intArrayOf(0))))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  private object Port : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = Album()
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private val settings = Settings()
  private val pages = PageTimelines(Port, work)
  private val session = SearchSession(work, pages, open = { scope, state, warmed, inside ->
    SearchModel(scope, LibraryServer(), inside, state, settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), beside = Album().scope, warmed = warmed)
  })
  private val page = 7
  private val timeline = pages.of(page).open(TimelineScope.Other("album", "al"))!!

  private fun rows() = (timeline.state.value as? TimelineState.Ready)?.snapshot?.size

  /** The album page as the app draws it, with the search's controls over it while one is open. */
  private fun showPage() {
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme {
            val shown by timeline.state.collectAsStateWithLifecycle()
            val model by session.model.collectAsStateWithLifecycle()
            val count = (shown as? TimelineState.Ready)?.snapshot?.size ?: 0
            Box(Modifier.fillMaxSize()) {
              LazyColumn(Modifier.fillMaxSize().testTag("grid")) {
                items(count) { i -> Text("photo $i", Modifier.fillMaxWidth().height(56.dp)) }
              }
              model?.let { SearchControls(it, {}) }
            }
          }
        }
      }
    }
    compose.waitUntil(5_000) { rows() == 5 }
  }

  private fun searchAlbum(): SearchModel {
    compose.runOnIdle { session.follow(SearchAt(Tab.Photos, 1, page, PageSearch.encode(SearchScope.Album("al")))) }
    compose.waitUntil(5_000) { rows() == 40 }
    val model = session.model.value!!
    compose.waitUntil(5_000) { model.options.value.isSettled }
    return model
  }

  private fun gone(tag: String) = compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag(tag).assertDoesNotExist() }.isSuccess }

  @Test
  fun `from an album's search, a value picked in a widget of the Filters page narrows the page, and Show N closes onto it`() {
    showPage()
    val model = searchAlbum()
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("widget-albums").assertDoesNotExist()
    compose.onNodeWithTag("value-people-Anna").performClick()
    // At once, under the page: the album's grid holds Anna's 30.
    compose.waitUntil(5_000) { rows() == 30 }
    assertEquals(listOf("Anna"), model.state.value.filters.people.map { it.name })
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("filters-show").assertTextContains("Show 30 photos") }.isSuccess }
    compose.onNodeWithTag("filters-show").performClick()
    gone("filters-page")
    assertEquals(30, rows())
    compose.onNodeWithTag("quick-people").assertIsSelected()
  }
}
