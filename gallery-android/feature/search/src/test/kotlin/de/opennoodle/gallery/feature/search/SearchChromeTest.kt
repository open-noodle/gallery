package de.opennoodle.gallery.feature.search

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.GroupingControl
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.UUID

/** The field, the count and what lies over the photos. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class SearchChromeTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  // Not the main looper's, which a paused clock holds: the engine's pauses are real ones here.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = scope.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  /** 40 photos, 3 in Japan, none in Peru; Chile cannot be read. */
  private class Server : SearchServer {
    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true)
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>) = OptionsPart()
    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> = when (params.country) {
      "Chile" -> throw AppException(AppError.Unreachable)
      "Peru" -> emptyList()
      "Japan" -> listOf(SearchBucket("2024-06-01", 3))
      else -> listOf(SearchBucket("2024-06-01", 40))
    }

    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(
      List(5) { SearchHit(UUID(0x9000L + it, it.toLong()).toString(), null, false, null, false, null, null, null, "timeline", 1f) }, null,
    )
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  private class FakeGrouping : GroupingControl {
    override var current by mutableStateOf(Grouping.All)
    override fun choose(grouping: Grouping) {
      current = grouping
    }
  }

  private fun model(scope: SearchScope = SearchScope.Photos()) =
    SearchModel(scope, Server(), this.scope, SearchState(), Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))

  @Composable
  private fun Window(content: @Composable () -> Unit) = ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) { GalleryTheme { content() } }
  }

  private fun shown(model: SearchModel) = compose.waitUntil(5_000) { model.answer.value != Answer.Searching }

  @Test
  fun `the count says photos in the Library, matches with a filter elsewhere, and the grouping outside All`() {
    val library = model()
    val album = model(SearchScope.Album("a"))
    val grouping = FakeGrouping()
    compose.setContent {
      Window {
        Column {
          Box(Modifier.testTag("library")) { SearchCount(library, grouping) }
          Box(Modifier.testTag("album")) { SearchCount(album, null) }
        }
      }
    }
    fun count(of: String) = compose.onNode(hasTestTag("search-count") and hasAnyAncestor(hasTestTag(of)))
    shown(library)
    count("library").assertTextContains("40 photos")
    grouping.choose(Grouping.Months)
    count("library").assertTextContains("40 photos · Months")
    compose.runOnIdle { library.update { it.place(PlacePick("Japan")) } }
    compose.waitUntil(5_000) { library.total.value == 3 }
    count("library").assertTextContains("3 photos · Months")
    compose.runOnIdle { album.update { it.place(PlacePick("Japan")) } }
    compose.waitUntil(5_000) { album.total.value == 3 }
    count("album").assertTextContains("3 matches")
  }

  /** Given search open asking nothing, the count is the page's own, the device's photos with the server's, never "Searching…". */
  @Test
  fun `asking nothing, the count is the page's own photos, also while the search is busy`() {
    val model = model()
    var own by mutableStateOf<Int?>(126)
    compose.setContent { Window { SearchCount(model, FakeGrouping(), ownCount = own) } }
    compose.onNodeWithTag("search-count").assertTextContains("126 photos")
    shown(model)
    compose.onNodeWithTag("search-count").assertTextContains("126 photos")
    // Something asked: the search counts.
    own = null
    compose.onNodeWithTag("search-count").assertTextContains("40 photos")
  }

  @Test
  fun `the menu shows Years, Months and All, greyed but All under relevance, and sorts`() {
    val model = model()
    val grouping = FakeGrouping().apply { choose(Grouping.Months) }
    compose.setContent { Window { SearchCount(model, grouping) } }
    shown(model)
    compose.onNodeWithTag("search-count").performClick()
    compose.onNodeWithTag("search-show-Years").assertIsEnabled().performClick()
    assertEquals(Grouping.Years, grouping.current)
    compose.onNodeWithTag("search-count").performClick()
    compose.onNodeWithTag("search-sort-Oldest").performClick()
    compose.waitUntil(5_000) { model.state.value.order == SearchOrder.Oldest }
    compose.runOnIdle { model.update { it.submit("beach") } }
    compose.waitUntil(5_000) { grouping.current == Grouping.All }
    compose.onNodeWithTag("search-count").performClick()
    compose.onNodeWithTag("search-show-Years").assertIsNotEnabled()
    compose.onNodeWithTag("search-show-Years").assertTextContains("Sorted by relevance")
    compose.onNodeWithTag("search-sort-Relevance").assertExists()
    compose.onNodeWithTag("search-sort-Newest").performClick()
    compose.waitUntil(5_000) { grouping.current == Grouping.Years }
  }

  @Test
  fun `Return asks for photos that look like the text, which stands as a token two taps take away`() {
    val model = model(SearchScope.Album("a"))
    var closed = 0
    compose.setContent { Window { SearchBar(model, { closed++ }) } }
    compose.onNodeWithText("Search here").assertExists()
    compose.onNodeWithTag("search-field").performTextInput("dog on the beach")
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { model.state.value.query == Query.Text("dog on the beach") }
    // A tap selects the token, a second takes it away.
    compose.onNodeWithTag("search-token").assertTextContains("“dog on the beach”").performClick()
    compose.onNodeWithTag("search-token").performClick()
    compose.waitUntil(5_000) { model.state.value.query == Query.None }
    compose.onNodeWithTag("search-close").performClick()
    assertEquals(1, closed)
  }

  @Test
  fun `the x in the field takes the text and every filter at once, and shows with filters alone`() {
    val model = model(SearchScope.Album("a"))
    var closed = 0
    compose.setContent { Window { SearchBar(model, { closed++ }) } }
    compose.onAllNodesWithTag("search-clear-text").assertCountEquals(0)
    compose.onNodeWithTag("search-field").performTextInput("dog on the beach")
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { model.state.value.query == Query.Text("dog on the beach") }
    compose.onNodeWithTag("search-clear-text").assertExists()
    compose.onNodeWithTag("search-field").performTextInput("cat")
    compose.onNodeWithTag("search-clear-text").performClick()
    compose.waitUntil(5_000) { model.state.value.isEmpty }
    compose.onAllNodesWithTag("search-clear-text").assertCountEquals(0)
    assertEquals("search stays open", 0, closed)
  }

  @Test
  fun `nothing matches offers Clear filters, and a failure Retry`() {
    val model = model()
    compose.setContent { Window { SearchMessages(model) } }
    compose.runOnIdle { model.update { it.place(PlacePick("Peru")) } }
    compose.waitUntil(5_000) { model.answer.value == Answer.Nothing }
    compose.onNodeWithTag("search-nothing").assertExists()
    compose.onNodeWithTag("search-clear").performClick()
    compose.waitUntil(5_000) { model.state.value.isEmpty }
    compose.runOnIdle { model.update { it.place(PlacePick("Chile")) } }
    compose.waitUntil(5_000) { model.answer.value == Answer.Failed }
    compose.onNodeWithTag("search-retry").assertExists()
  }

  /** Videos of 1999: none. Seven videos at other times; no photo of 1999 either. */
  private class Nothing1999 : SearchServer {
    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart = when (dimensions.singleOrNull()) {
      null -> OptionsPart(availability = de.opennoodle.gallery.core.rest.search.SearchAvailability(true, true, true, true, true, true, true, true, true, true, true))
      SearchDimension.Time -> OptionsPart(months = listOf(de.opennoodle.gallery.core.rest.search.MonthCount(2024, 6, 7)))
      SearchDimension.MediaTypes -> OptionsPart(
        mediaTypes = listOf(de.opennoodle.gallery.core.rest.search.MediaTypeOption(de.opennoodle.gallery.core.rest.search.SearchKind.Image, 0), de.opennoodle.gallery.core.rest.search.MediaTypeOption(de.opennoodle.gallery.core.rest.search.SearchKind.Video, 0)),
      )
      else -> OptionsPart()
    }
    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean) =
      if (params.takenAfter != null) emptyList() else listOf(SearchBucket("2024-06-01", 7))
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  @Test
  fun `nothing matches offers the one filter to drop that brings photos back, from the options loaded, not one that brings none`() {
    val start = SearchState().media(de.opennoodle.gallery.core.rest.search.MediaFilter.Videos).date(de.opennoodle.gallery.core.rest.search.DateFilter.Year(1999))
    val model = SearchModel(SearchScope.Photos(), Nothing1999(), scope, start, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))
    compose.setContent { Window { SearchMessages(model) } }
    compose.waitUntil(5_000) { model.answer.value == Answer.Nothing && model.options.value.isSettled }
    compose.onNodeWithTag("search-without-when").assertTextContains("Without 1999 · 7 photos")
    compose.onNodeWithTag("search-without-mediaType").assertDoesNotExist()
    compose.onNodeWithTag("search-clear").assertDoesNotExist()
    compose.onNodeWithTag("search-without-when").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.date == null }
    assertEquals(de.opennoodle.gallery.core.rest.search.MediaFilter.Videos, model.state.value.filters.media)
  }
}
