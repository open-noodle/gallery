package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The quick bar's pickers end to end, across the real seams below the screen: the navigation's search on an album page ([SearchSession]), the
 * page's timeline ([PageTimelines]) that its grid draws, the search engine over a server that narrows as Gallery's does, the quick bar
 * and the People picker in its pull-up sheet. A person picked in the sheet narrows the page's own grid at once, while the sheet stays
 * at half height and the grid above it still scrolls and takes taps.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchPickerFlowTest {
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

  @Test
  fun `on an album, a person picked in the sheet narrows the page's own grid, which stays live above the half sheet`() {
    val server = LibraryServer()
    val pages = PageTimelines(Port, work)
    val session = SearchSession(work, pages, open = { scope, state, warmed, inside ->
      SearchModel(scope, server, inside, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), beside = Album().scope, warmed = warmed)
    })
    val page = 7
    // The page as the app draws it: its photos through its own port, which the search stands in.
    val timeline = pages.of(page).open(TimelineScope.Other("album", "al"))!!
    val list = LazyListState()
    var tapped = -1
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme {
            val shown by timeline.state.collectAsStateWithLifecycle()
            val model by session.model.collectAsStateWithLifecycle()
            val rows = (shown as? TimelineState.Ready)?.snapshot?.size ?: 0
            Box(Modifier.fillMaxSize()) {
              // The page's grid, a row a photo.
              LazyColumn(Modifier.fillMaxSize().testTag("grid"), list) {
                items(rows) { i -> Text("photo $i", Modifier.fillMaxWidth().height(56.dp).clickable { tapped = i }.testTag("photo-$i")) }
              }
              model?.let { SearchControls(it, {}) }
            }
          }
        }
      }
    }
    fun rows() = (timeline.state.value as? TimelineState.Ready)?.snapshot?.size
    compose.waitUntil(5_000) { rows() == 5 }

    // Search opens on the album, asking nothing: the album keeps its own five.
    compose.runOnIdle { session.follow(SearchAt(Tab.Photos, 1, page, PageSearch.encode(SearchScope.Album("al")))) }
    compose.waitUntil(5_000) { session.model.value?.index?.value != null }
    assertEquals(5, rows())
    val model = session.model.value!!
    compose.waitUntil(5_000) { model.options.value.people != null }

    compose.onNodeWithTag("quick-people").performClick()
    compose.onNodeWithTag("person-Anna").performClick()
    compose.waitUntil(5_000) { rows() == 30 }
    assertEquals("the album's search asks for Anna", listOf("Anna"), model.state.value.filters.people.map { it.name })
    compose.onNodeWithTag("picker-people").assertExists()

    // Above the half sheet the grid still scrolls and takes taps.
    compose.onNodeWithTag("grid").performTouchInput { swipeUp(startY = height * .4f, endY = height * .05f) }
    compose.waitForIdle()
    assertTrue("the grid scrolled under the open sheet", list.firstVisibleItemIndex > 0)
    val first = list.firstVisibleItemIndex
    compose.onNodeWithTag("photo-${first + 1}").performClick()
    assertEquals(first + 1, tapped)
    compose.onNodeWithTag("picker-people").assertExists()

    // The search ends: the album's own photos again.
    compose.runOnIdle { session.follow(null) }
    compose.waitUntil(5_000) { rows() == 5 }
  }
}
