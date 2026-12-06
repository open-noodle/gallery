package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.rest.search.CameraMakeOption
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.CountryOption
import de.opennoodle.gallery.core.rest.search.MediaTypeOption
import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.RatingOption
import de.opennoodle.gallery.core.rest.search.SearchAvailability
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchKind
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TagOption
import de.opennoodle.gallery.core.rest.search.recentsOf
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
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The field, the chips, the count and the sheets (`photos_search_mode_test.dart`, `filters_sheet_test.dart`,
 * `scoped_search_test.dart`), over a server that answers at once.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class SearchHeadTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

  @After
  fun end() = scope.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = state.update(edit)
  }

  private class Server(var smart: Boolean = true, var people: Boolean = true) : SearchServer {
    val asked = mutableListOf<SearchParams>()
    private val all = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true)

    override suspend fun capabilities() = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = smart, ocr = true)
    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
      asked += params
      val narrowed = params.country != null
      return when (dimensions.singleOrNull()) {
        null -> OptionsPart(availability = all.copy(hasPeople = people))
        SearchDimension.Total -> OptionsPart(total = if (narrowed) 3 else 40)
        SearchDimension.Time -> OptionsPart(months = listOf(MonthCount(2024, 6, 30), MonthCount(2023, 1, 10)))
        SearchDimension.People -> OptionsPart(people = if (people) listOf(PersonOption("person:a", "Anna", 12), PersonOption("person:b", "Ben", 4)) else emptyList())
        SearchDimension.Tags -> OptionsPart(tags = listOf(TagOption("t1", "beach", 5)))
        SearchDimension.Places -> OptionsPart(countries = listOf(CountryOption("Japan", 3, listOf(CityOption("Kyoto", 3))), CountryOption("Portugal", 2, listOf(CityOption("Lisbon", 2)))))
        SearchDimension.Cameras -> OptionsPart(cameras = (1..7).map { CameraMakeOption("Make $it", 10 - it, emptyList()) })
        SearchDimension.Ratings -> OptionsPart(ratings = listOf(RatingOption(3, 4), RatingOption(5, 2)))
        SearchDimension.MediaTypes -> OptionsPart(mediaTypes = listOf(MediaTypeOption(SearchKind.Image, 30), MediaTypeOption(SearchKind.Video, 10)))
      }
    }

    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean) = listOf(SearchBucket("2024-06-01", if (params.country != null) 3 else 40))
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  private val settings = Settings()

  private fun model(server: Server, scope: SearchScope = SearchScope.Photos(), online: Boolean = true) =
    SearchModel(scope, server, this.scope, SearchState(), settings, "me", MutableStateFlow(online), today = { LocalDate.of(2026, 12, 3) }, timing = SearchTiming(0, 0))

  @Composable
  private fun Window(size: DpSize = DpSize(412.dp, 915.dp), dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
    DeviceConfigurationOverride(
      DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
        DeviceConfigurationOverride.Locales(LocaleList(language)) then
        DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
    ) {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) { GalleryTheme { content() } }
      }
    }
  }

  @Composable
  private fun Head(model: SearchModel, wide: Boolean = false) {
    val state by model.state.collectAsStateWithLifecycle()
    val options by model.options.collectAsStateWithLifecycle()
    val answer by model.answer.collectAsStateWithLifecycle()
    val total by model.total.collectAsStateWithLifecycle()
    val online by model.online.collectAsStateWithLifecycle()
    val capabilities by model.core.capabilities.collectAsStateWithLifecycle()
    val words = Words(de.opennoodle.gallery.ui.design.strings.LocalStrings.current)
    Head(model, state, options, capabilities, answer, total, online, words, wide, false, { sheet = it }, {}, Modifier)
    sheet?.let { FilterSheet(it, model, state, options, words) { sheet = null } }
  }

  private var sheet by androidx.compose.runtime.mutableStateOf<Sheet?>(null)

  private fun settled(model: SearchModel) = compose.waitUntil(5_000) { model.options.value.isSettled && model.answer.value == Answer.Shown }

  @Test
  fun `the chips are there where the screen has something, and a set one says what and takes it away`() {
    val model = model(Server(people = false))
    compose.setContent { Window { Head(model) } }
    settled(model)
    compose.onNodeWithTag("search-count").assertTextContains("40 photos and videos")
    assertTrue("no people in the whole scope: no chip", compose.onAllNodesWithText("People").fetchSemanticsNodes().isEmpty())
    compose.runOnIdle { model.update { it.place(PlacePick("Japan")) } }
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    try {
      compose.waitUntil(5_000) { model.total.value == 3 }
    } catch (e: Throwable) {
      throw AssertionError("total ${model.total.value} place ${model.state.value.filters.place} results ${model.core.results.value.forState?.filters?.place} loading ${model.core.results.value.loading} options ${model.options.value.forState?.filters?.place}", e)
    }
    compose.onNodeWithTag("chip:Places").assertTextContains("Japan")
    compose.onNodeWithContentDescription("Remove Japan filter").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.place == null }
  }

  @Test
  fun `@ offers people of the answer, taking one sets it and empties the field`() {
    val model = model(Server())
    compose.setContent { Window { Head(model) } }
    settled(model)
    compose.onNodeWithTag("search-field").performClick()
    compose.onNodeWithTag("search-field").performTextInput("@an")
    compose.onNodeWithText("Anna").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.people.map { it.filterId } == listOf("person:a") }
    compose.onNodeWithTag("chip:People").assertTextContains("Anna")
  }

  @Test
  fun `Enter makes the text a query where the server has smart search, and it is remembered`() {
    val model = model(Server())
    compose.setContent { Window { Head(model) } }
    settled(model)
    compose.onNodeWithTag("search-field").performClick()
    compose.onNodeWithTag("search-field").performTextInput("red car")
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { model.state.value.query == Query.Text("red car") }
    assertEquals(SearchOrder.Relevance, model.state.value.order)
    assertEquals(listOf("red car"), settings.state.value.search.recentsOf("me").texts)
    compose.onNodeWithTag("search-token").assertTextContains("red car")
  }

  @Test
  fun `without smart search Enter looks for the words in the photo instead`() {
    val model = model(Server(smart = false))
    compose.setContent { Window { Head(model) } }
    settled(model)
    compose.onNodeWithTag("search-field").performClick()
    compose.onNodeWithTag("search-field").performTextInput("menu")
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { model.state.value.filters.text.ocr == "menu" }
    assertEquals(Query.None, model.state.value.query)
  }

  @Test
  fun `the filters sheet counts stars as at least, five makes before more, and Favorites applies at once`() {
    val model = model(Server())
    compose.setContent { Window { Head(model) } }
    settled(model)
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNode(hasText("≥ 3 stars · 6")).assertExists()
    compose.onNodeWithText("Show 2 more").assertExists()
    compose.onNodeWithText("Favorites only").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.favoritesOnly }
  }

  /** The keyboard's side of the field, as a soft keyboard sees it: what it composes, and what it commits. */
  private fun keyboard(): android.view.inputmethod.InputConnection {
    val view = compose.activity.window.decorView.findViewWithTag<android.view.View>(null) ?: compose.activity.window.decorView
    fun find(v: android.view.View): android.view.View? = if (v.onCheckIsTextEditor()) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    val editor = requireNotNull(compose.runOnIdle { find(view) }) { "no text editor" }
    return requireNotNull(compose.runOnIdle { editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()) })
  }

  private fun takenLeavesNothing(typed: String, take: () -> Unit) {
    val model = model(Server())
    compose.setContent { Window { Head(model) } }
    settled(model)
    compose.onNodeWithTag("search-field").performClick()
    val ime = keyboard()
    compose.runOnIdle { ime.setComposingText(typed, 1) }
    compose.waitForIdle()
    take()
    // What SwiftKey does then: it commits its composing text once more.
    compose.runOnIdle {
      ime.commitText(typed, 1)
      ime.finishComposingText()
    }
    compose.waitForIdle()
    compose.onNodeWithTag("search-field").assert(hasText("", substring = false))
  }

  @Test
  fun `a keyboard that commits its composing text again after a line was taken by Enter does not bring the text back`() =
    takenLeavesNothing("#bea") { compose.onNodeWithTag("search-field").performImeAction() }

  @Test
  fun `the same after a tap on the line`() = takenLeavesNothing("@an") { compose.onNodeWithText("Anna").performClick() }

  @Test
  fun `what stands where the photos would lies on a surface of its own, readable on any photo`() {
    compose.setContent { Window(dark = true) { Message(Answer.Offline, false, Words(de.opennoodle.gallery.ui.design.strings.LocalStrings.current), {}, Modifier) } }
    compose.onNodeWithTag("search-message").assert(hasAnyChild(hasText("Search needs the server")))
  }

  @Test
  fun `offline the field says search needs the server and takes nothing`() {
    val model = model(Server(), online = false)
    compose.setContent { Window { Head(model) } }
    compose.waitUntil(5_000) { model.answer.value == Answer.Offline }
    assertTrue(compose.onAllNodesWithText("Search needs the server", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    compose.onNodeWithTag("search-field").assertIsNotEnabled()
  }

  @Test
  fun `a person's page holds its person, and its hint names them`() {
    val model = model(Server(), SearchScope.PersonalPerson("a", "Anna"))
    compose.setContent { Window { Head(model) } }
    settled(model)
    compose.onNodeWithText("Search Anna's photos", useUnmergedTree = true).assertExists()
    assertEquals(listOf("a"), model.core.results.value.params?.personIds)
  }

  @Test
  fun `dark, right to left and twice the text draw the same parts`() {
    val model = model(Server())
    compose.setContent { Window(dark = true, language = "ar", fontScale = 2f) { Head(model) } }
    settled(model)
    compose.onNodeWithTag("search-field").assertExists()
    compose.onNodeWithTag("search-order").assertExists()
    compose.onNodeWithTag("search-chips").assertExists()
  }
}
