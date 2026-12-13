package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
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
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.recentsOf
import de.opennoodle.gallery.core.rest.search.withRecents
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicInteger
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
 * Typing in search end to end, across the real seams below the screen: the navigation's search of the Library ([SearchSession]) with its
 * typing ([SearchSession.typing]) kept in the settings, the page's timeline ([PageTimelines]) that its grid draws, the search engine
 * over a server that narrows as Gallery's does, and the field, its tokens and the typing panel. "kyto" finds Kyoto; "kyoto" exactly,
 * Return applies it as a token and the grid narrows; Backspace in the empty field takes it away. The panel, opened and closed three
 * times, follows the albums and spaces by one reader at most, and none once it is closed; the search, ended, is a recent.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchTypingFlowTest {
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

  @Test
  fun `in the Library, kyto finds Kyoto, Return on kyoto narrows the grid to it, Backspace takes it away, and the lists are let go`() {
    val server = LibraryServer()
    val settings = Settings()
    val pages = PageTimelines(Port, work)
    // As App wires it: the recents kept in the user's settings, the albums and spaces followed through [lists].
    val readers = AtomicInteger()
    var most = 0
    val typing = de.opennoodle.gallery.core.rest.search.TypingModel(work).apply {
      keep = { recents -> settings.change { it.copy(search = it.search.withRecents("me", recents)) } }
      restore(settings.state.value.search.recentsOf("me"))
      lists = flow {
        most = maxOf(most, readers.incrementAndGet())
        try {
          emit(emptyList())
          awaitCancellation()
        } finally {
          readers.decrementAndGet()
        }
      }
    }
    val session = SearchSession(work, pages, open = { scope, state, warmed, inside ->
      SearchModel(scope, server, inside, state, settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0), beside = TimelineScope.Other("library", "lib"), warmed = warmed)
    }, typing = typing)
    val page = PageSearch.photosRoot
    val timeline = pages.of(page).open(TimelineScope.Other("library", "lib"))!!
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme {
            val shown by timeline.state.collectAsStateWithLifecycle()
            val model by session.model.collectAsStateWithLifecycle()
            val rows = (shown as? TimelineState.Ready)?.snapshot?.size ?: 0
            Box(Modifier.fillMaxSize()) {
              LazyColumn(Modifier.fillMaxSize().testTag("grid")) {
                items(rows) { i -> Text("photo $i", Modifier.fillMaxWidth().height(56.dp).testTag("photo-$i")) }
              }
              model?.let { SearchControls(it, {}, typing = session.typing) }
            }
          }
        }
      }
    }
    fun rows() = (timeline.state.value as? TimelineState.Ready)?.snapshot?.size
    fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    compose.waitUntil(5_000) { rows() == 3 }

    val at = SearchAt(Tab.Photos, 0, page, PageSearch.encode(SearchScope.Photos()))
    compose.runOnIdle { session.follow(at) }
    // Asking nothing, the Library keeps its own three.
    compose.waitUntil(5_000) { session.model.value?.index?.value != null }
    assertEquals(3, rows())
    val model = session.model.value!!
    compose.waitUntil(5_000) { model.options.value.countries != null }

    // A typo still finds Kyoto among the filters, with no request for it.
    compose.onNodeWithTag("search-field").performClick()
    val asked = server.requests.get()
    compose.onNodeWithTag("search-field").performTextInput("kyto")
    val kyoto = "typing-places:Japan\u001FKyoto"
    compose.waitUntil(5_000) { exists(kyoto) }
    assertEquals("typing asks nothing", asked, server.requests.get())

    // The exact name: Return applies it, as a token, and the page's own grid narrows.
    compose.onNodeWithTag("search-field").performTextReplacement("kyoto")
    compose.waitUntil(5_000) { typing.text.value == "kyoto" }
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { rows() == 2 }
    assertEquals(PlacePick("Japan", city = "Kyoto"), model.state.value.filters.place)
    compose.onNodeWithTag("search-token-places-place").assertExists()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()

    // Backspace in the empty field selects the token, a second Backspace takes it away.
    compose.onNodeWithTag("search-field").performClick()
    compose.onNodeWithTag("search-field").performKeyInput { pressKey(Key.Backspace) }
    compose.waitForIdle()
    assertEquals(PlacePick("Japan", city = "Kyoto"), model.state.value.filters.place)
    compose.onNodeWithTag("search-field").performKeyInput { pressKey(Key.Backspace) }
    // Nothing asked again: the page's own photos.
    compose.waitUntil(5_000) { rows() == 3 }
    compose.onNodeWithTag("search-token-places-place").assertDoesNotExist()

    // Closed and opened three times: one reader at most while open, none once closed.
    compose.onNodeWithTag("search-hide-keyboard").performClick()
    compose.waitUntil(5_000) { readers.get() == 0 }
    repeat(3) {
      compose.onNodeWithTag("search-field").performClick()
      compose.waitUntil(5_000) { readers.get() == 1 }
      compose.onNodeWithTag("search-hide-keyboard").performClick()
      compose.waitUntil(5_000) { readers.get() == 0 }
    }
    assertEquals(1, most)

    // The search, once more on Kyoto, ends: a recent in the settings, offered before typing next time.
    model.update { it.place(PlacePick("Japan", city = "Kyoto")) }
    compose.waitUntil(5_000) { rows() == 2 }
    compose.runOnIdle { session.follow(null) }
    compose.waitUntil(5_000) { rows() == 3 }
    assertEquals(PlacePick("Japan", city = "Kyoto"), settings.state.value.search.recentsOf("me").searches.single().filters.place)
    compose.runOnIdle { session.follow(at) }
    compose.waitUntil(5_000) { session.model.value?.index?.value != null }
    compose.onNodeWithTag("search-field").performClick()
    compose.waitUntil(5_000) { exists("typing-recent-0") }
    compose.onNodeWithTag("typing-recent-0").performClick()
    compose.waitUntil(5_000) { rows() == 2 }
  }
}
