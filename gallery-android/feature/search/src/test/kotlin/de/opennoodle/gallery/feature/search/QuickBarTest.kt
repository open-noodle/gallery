package de.opennoodle.gallery.feature.search

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextContains
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.SearchSettings
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.CountryOption
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CompletableDeferred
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

/** The quick bar and its pickers (iOS `SearchPickerTests`) over a server that narrows as Gallery's does. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class QuickBarTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = scope.cancel()

  private class Settings(search: SearchSettings = SearchSettings()) : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings(search = search))
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  private val server = LibraryServer()
  private var settings = Settings()

  private fun model(scope: SearchScope = SearchScope.Photos(), state: SearchState = SearchState()) =
    SearchModel(scope, server, this.scope, state, settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))

  @Composable
  private fun Window(recent: List<String> = emptyList(), content: @Composable () -> Unit) = ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(
      LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current), LocalRecentPeople provides { recent },
    ) { GalleryTheme { content() } }
  }

  private fun show(model: SearchModel, recent: List<String> = emptyList()) {
    compose.setContent { Window(recent) { SearchControls(model, {}) } }
    compose.waitUntil(5_000) { model.options.value.people != null }
  }

  private fun value(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

  @Test fun `given the Library, the bar shows People, When and Places, none on`() {
    show(model())
    for (id in listOf("people", "when", "places")) compose.onNodeWithTag("quick-$id").assertIsEnabled().assertIsNotSelected()
    compose.onNodeWithTag("quick-favorites").assertDoesNotExist()
    assertEquals("", value("search-filters"))
  }

  @Test fun `a toggle among the quick filters flips at once and opens no picker`() {
    settings = Settings(SearchSettings(searchLayout = layout("people", "favorites", "when")))
    val model = model()
    show(model)
    compose.onNodeWithTag("quick-favorites").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.favoritesOnly }
    compose.onNodeWithTag("picker-favorites").assertDoesNotExist()
    compose.onNodeWithTag("quick-favorites").assertIsSelected()
    compose.onNodeWithTag("quick-favorites").performClick()
    compose.waitUntil(5_000) { !model.state.value.filters.favoritesOnly }
  }

  @Test fun `a long press opens the Filters page in edit mode and is not also a tap`() {
    show(model())
    compose.onNodeWithTag("quick-people").performTouchInput { longClick() }
    compose.waitForIdle()
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("picker-people").assertDoesNotExist()
    compose.onNodeWithTag("quick-people").assert(SemanticsMatcher("has Edit filters") { node ->
      node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)?.any { it.label == "Edit Filters" } == true
    })
  }

  @Test fun `filters on outside the bar badge the Filters button, which leaves out the query and the page's own`() {
    val model = model(state = SearchState().minRating(3).submit("dogs"))
    show(model)
    compose.waitUntil(5_000) { value("search-filters") == "Active: 1" }
    compose.onNodeWithTag("filters-page").assertDoesNotExist()
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
    // On the Favorites page, Favorites is the page's.
    val favorites = model(SearchScope.Favorites, SearchState().favoritesOnly(true))
    assertEquals(0, favorites.quickBar.value.elsewhere)
  }

  @Test fun `People picks at once, reads the names on its icon, greys who would leave nothing, and asks the server for nothing itself`() {
    val model = model()
    show(model)
    compose.waitUntil(5_000) { model.answer.value == Answer.Shown }
    compose.waitForIdle()
    val asked = server.requests.get()
    compose.onNodeWithTag("quick-people").performClick()
    compose.onNodeWithTag("picker-people").assertExists()
    compose.waitForIdle()
    assertEquals("opening a picker asks nothing", asked, server.requests.get())
    compose.onNodeWithTag("person-Anna").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.people.map { it.name } == listOf("Anna") }
    // Its answer narrows the others: Ella is never with Anna.
    compose.waitUntil(5_000) { model.options.value.people?.firstOrNull { it.name == "Ella" }?.count == 0 }
    compose.onNodeWithTag("person-Ella").assertIsNotEnabled()
    compose.onNodeWithTag("person-Ben").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.people.size == 2 }
    compose.onNodeWithTag("person-Anna").assertIsSelected()
    compose.waitUntil(5_000) { value("quick-people") == "Anna and Ben" }
    compose.onNodeWithTag("quick-people").assertIsSelected()
    compose.onNodeWithTag("picker-clear").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.people.isEmpty() }
  }

  @Test fun `the Recent row shows who was updated last, and hides while a name is typed`() {
    show(model(), recent = listOf("b1", "e1"))
    compose.onNodeWithTag("quick-people").performClick()
    compose.onNodeWithTag("people-recent").assertExists()
    compose.onNodeWithTag("picker-search").performTextInput("ann")
    compose.onNodeWithTag("people-recent").assertDoesNotExist()
    compose.onAllNodesWithTag("person-Anna").fetchSemanticsNodes().let { assertEquals(1, it.size) }
    compose.onNodeWithTag("person-Ben").assertDoesNotExist()
  }

  @Test fun `the sort by name is kept in the settings`() {
    show(model())
    compose.onNodeWithTag("quick-people").performClick()
    compose.onNodeWithTag("people-sort").performClick()
    compose.onNodeWithTag("sort-name").performClick()
    compose.waitUntil(5_000) { settings.state.value.search.peopleByName }
  }

  @Test fun `a list still on its way is a skeleton, never a spinner`() {
    server.lists = CompletableDeferred()
    val model = model()
    compose.setContent { Window { SearchControls(model, {}) } }
    compose.onNodeWithTag("quick-places").performClick()
    compose.onNodeWithTag("skeleton").assertExists()
    server.lists!!.complete(Unit)
    compose.waitUntil(5_000) { model.options.value.countries != null }
    compose.onNodeWithTag("place-Japan").assertExists()
  }

  @Test fun `When takes one period at a time, opens a year's months, and greys the empty ones`() {
    val model = model()
    show(model)
    compose.onNodeWithTag("quick-when").performClick()
    compose.waitUntil(5_000) { model.options.value.months != null }
    compose.onNodeWithTag("year-2024").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.date == DateFilter.Year(2024) }
    compose.onNodeWithTag("months-2024").performClick()
    compose.onNodeWithTag("month-2024-3").assertIsNotEnabled()
    compose.onNodeWithTag("month-2024-6").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.date == DateFilter.Month(2024, 6) }
    compose.onNodeWithTag("month-2024-6").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.date == null }
    compose.onNodeWithTag("range-Today").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.date is DateFilter.Quick }
  }

  @Test fun `Places opens a country at the city typed, and tapping the chosen place again clears it`() {
    val model = model()
    show(model)
    compose.onNodeWithTag("quick-places").performClick()
    compose.waitUntil(5_000) { model.options.value.countries != null }
    compose.onNodeWithTag("picker-search").performTextInput("kyo")
    compose.onNodeWithTag("place-Kyoto").performClick()
    compose.onNodeWithTag("place-Portugal").assertDoesNotExist()
    compose.waitUntil(5_000) { model.state.value.filters.place == PlacePick("Japan", city = "Kyoto") }
    compose.onNodeWithTag("place-Kyoto").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.place == null }
  }

  @Test @Config(qualifiers = "+hu") fun `in another language a country is said and found in it, and the filter keeps the name the server stores`() {
    val model = model()
    show(model)
    compose.onNodeWithTag("quick-places").performClick()
    compose.waitUntil(5_000) { model.options.value.countries != null }
    compose.onNodeWithTag("picker-search").performTextInput("japán")
    compose.onNodeWithTag("place-Portugal").assertDoesNotExist()
    compose.onNodeWithTag("place-Japan").assertTextContains("Japán").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.place == PlacePick("Japan") }
  }

  @Test fun `Text has three fields, the file name and description shut during a text search`() {
    settings = Settings(SearchSettings(searchLayout = layout("text")))
    val model = model(state = SearchState().submit("dogs"))
    show(model)
    compose.onNodeWithTag("quick-text").performClick()
    compose.onNodeWithTag("text-ocr").assertIsEnabled()
    compose.onNodeWithTag("text-file").assertIsNotEnabled()
    compose.onNodeWithTag("text-description").assertIsNotEnabled()
  }

  @Test fun `Clear in the Text picker empties its fields, and closing it puts nothing back`() {
    settings = Settings(SearchSettings(searchLayout = layout("text")))
    val model = model(state = SearchState().text(de.opennoodle.gallery.core.rest.search.TextFilters(ocr = "receipt")))
    show(model)
    compose.onNodeWithTag("quick-text").performClick()
    compose.onNodeWithTag("text-ocr").assertTextContains("receipt")
    compose.onNodeWithTag("picker-clear").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.text.isEmpty }
    compose.onNodeWithTag("text-ocr").assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
    val close = compose.onNodeWithTag("picker-text").fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Close" }
    compose.runOnIdle { close.action() }
    compose.waitUntil(5_000) { compose.onAllNodesWithTag("picker-text").fetchSemanticsNodes().isEmpty() }
    assertEquals(de.opennoodle.gallery.core.rest.search.TextFilters(), model.state.value.filters.text)
  }

  private fun layout(vararg quick: String) =
    """{"hidden":[],"quick":[${quick.joinToString(",") { "\"$it\"" }}],"v":1,"widgets":[{"id":"people","size":"small"},{"id":"when","size":"small"},{"id":"places","size":"medium"},{"id":"favorites","size":"tile"},{"id":"mediaType","size":"strip"},{"id":"archived","size":"tile"},{"id":"rating","size":"row"},{"id":"tags","size":"strip"},{"id":"camera","size":"strip"},{"id":"text","size":"row"},{"id":"albums","size":"tile"},{"id":"untagged","size":"tile"}]}"""

  @Test
  @Config(fontScale = 2f)
  fun `at the largest text no name in the Places list breaks inside a word`() {
    val abroad = object : SearchServer by server {
      override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>) =
        if (dimensions.singleOrNull() != SearchDimension.Places) server.options(params, dimensions)
        else OptionsPart(countries = listOf("Germany" to "Berlin", "Bosnia and Herzegovina" to "Mostar").map { (country, city) -> CountryOption(country, 1204, listOf(CityOption(city, 1204))) })
    }
    show(SearchModel(SearchScope.Photos(), abroad, scope, SearchState(), settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0)))
    compose.onNodeWithTag("quick-places").performClick()
    for ((name, lines) in listOf("Germany" to listOf("Germany"), "Bosnia and Herzegovina" to listOf("Bosnia and", "Herzegovina"))) {
      val results = mutableListOf<TextLayoutResult>()
      compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
      assertEquals(lines, results.single().run { List(lineCount) { name.substring(getLineStart(it), getLineEnd(it)).trim() } })
      compose.onNodeWithTag("cities-$name").assertExists()
    }
  }
}
