package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.ui.design.shell.BackGesture
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.test.junit4.StateRestorationTester
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The Filters page (iOS `FiltersPageTests`): opened from the Filters button, drawn from `searchLayout` by
 * the packer, its widgets picking at once, their pickers over the page, Clear, "Show N photos", Back and Escape.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class FiltersPageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = scope.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  private val back = BackOrder()

  private fun model(scope: SearchScope = SearchScope.Photos(), state: SearchState = SearchState()) =
    SearchModel(scope, LibraryServer(), this.scope, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))

  @Composable
  private fun Window(policy: MotionPolicy = MotionPolicy.Reduced, content: @Composable () -> Unit) = ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalMotionPolicy provides policy, LocalHaptics provides Haptics(LocalView.current), LocalBackOrder provides back) {
      GalleryTheme { content() }
    }
  }

  /** The search's controls, the Filters page opened from its button, its lists loaded and its count known. */
  private fun open(model: SearchModel, fontScale: Float = 1f, policy: MotionPolicy = MotionPolicy.Reduced) {
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) { Window(policy) { SearchControls(model, {}) } }
    }
    compose.waitUntil(5_000) { model.options.value.isSettled && model.answer.value != Answer.Searching }
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
  }

  private fun show(count: Int) = compose.waitUntil(5_000) {
    runCatching { compose.onNodeWithTag("filters-show").assertTextContains("Show $count photos") }.isSuccess
  }

  private fun bounds(tag: String) = compose.onNodeWithTag(tag).getBoundsInRoot()

  @Test
  fun `the page draws the first-run layout, the packer's, and Show N says the photos and closes the page`() {
    open(model())
    show(40)
    val people = bounds("widget-people")
    val `when` = bounds("widget-when")
    val places = bounds("widget-places")
    // People 0,0 2×2; When 0,2 2×2; Places 2,0 4×2, on a grid of 312 dp: columns of 72, rows of 64, 8 between.
    assertEquals(24.dp, people.left)
    assertEquals(152.dp, people.right - people.left)
    assertEquals(136.dp, people.bottom - people.top)
    assertEquals(people.top, `when`.top)
    assertEquals(people.right + 8.dp, `when`.left)
    assertEquals(people.bottom + 8.dp, places.top)
    assertEquals(312.dp, places.right - places.left)
    compose.onNodeWithTag("filters-show").performClick()
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("filters-page").assertDoesNotExist() }.isSuccess }
  }

  @Test
  @Config(qualifiers = "+hu")
  fun `in another language the Places widget says the country in it, and the filter keeps the name the server stores`() {
    val model = model()
    open(model)
    compose.onNodeWithTag("value-places-Japán").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.place == PlacePick("Japan") }
  }

  @Test
  fun `values picked inside widgets of each kind filter at once and turn their widget on`() {
    val model = model()
    open(model)
    show(40)
    compose.onNodeWithTag("value-people-Anna").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.people.map { it.name } == listOf("Anna") }
    show(30)
    compose.onNodeWithTag("widget-people").assertIsSelected()
    compose.onNodeWithTag("value-when-2024").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.date == DateFilter.Year(2024) }
    compose.onNodeWithTag("value-rating-3").performScrollTo().performClick()
    compose.waitUntil(5_000) { model.state.value.filters.minRating == 3 }
    compose.onNodeWithTag("widget-rating").assertIsSelected()
    compose.onNodeWithTag("widget-favorites").performScrollTo().performClick()
    compose.waitUntil(5_000) { model.state.value.filters.favoritesOnly }
    compose.onNodeWithTag("widget-favorites").assertIsSelected()
    // Nothing else asked: the page stays open over the results.
    compose.onNodeWithTag("filters-page").assertExists()
  }

  @Test
  fun `a tap off the values opens the widget's picker over the page, which stays under it`() {
    val model = model()
    open(model)
    // The header's empty end: not a value.
    compose.onNodeWithTag("widget-tags").performScrollTo().performTouchInput { click(Offset(width - 10f, 12f)) }
    compose.onNodeWithTag("picker-tags").assertExists()
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("option-kyoto-trip").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.tags.map { it.value } == listOf("kyoto-trip") }
    // Back closes the picker first, then the page.
    runBlocking { back.go(flowOf(BackGesture(1f))) }
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("picker-tags").assertDoesNotExist() }.isSuccess }
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("widget-tags").assertIsSelected()
    runBlocking { back.go(flowOf(BackGesture(.5f), BackGesture(1f))) }
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("filters-page").assertDoesNotExist() }.isSuccess }
  }

  @Test
  fun `Clear shows while filters are set, takes all of them away, and goes with them`() {
    val model = model()
    open(model)
    compose.onNodeWithTag("filters-clear").assertDoesNotExist()
    compose.onNodeWithTag("value-people-Anna").performClick()
    compose.onNodeWithTag("widget-archived").performScrollTo().performClick()
    compose.waitUntil(5_000) { model.state.value.filters.archivedOnly && model.state.value.filters.people.isNotEmpty() }
    compose.onNodeWithTag("filters-clear").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.isEmpty }
    show(40)
    compose.onNodeWithTag("filters-clear").assertDoesNotExist()
    compose.onNodeWithTag("widget-archived").assertIsNotSelected()
  }

  /**
   * Given a back gesture under way on the page, when the arrow closes it and the gesture then moves and is cancelled (the app went
   * away meanwhile, or the finger came back), then the page still closes: nothing undoes a close once it started, so the page is
   * never left open with its arrow and its Back layer both spent (the owner's phone).
   */
  @Test
  fun `a close that started ends closed, whatever a back gesture does after it`() {
    // With motion: the close takes frames, in which the gesture moves and is cancelled.
    open(model(), policy = MotionPolicy.Full)
    val moves = kotlinx.coroutines.channels.Channel<BackGesture>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    moves.trySend(BackGesture(.3f))
    val gesture = scope.launch { back.go(moves.consumeAsFlow()) }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag("back").performClick()
    compose.mainClock.advanceTimeByFrame()
    moves.trySend(BackGesture(.4f))
    runBlocking { gesture.cancelAndJoin() }
    compose.mainClock.autoAdvance = true
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("filters-page").assertDoesNotExist() }.isSuccess }
  }

  /**
   * Given the Filters page open over a search, when the activity is recreated (a rotation, or the process ended and came back), then the
   * page is not restored, and the search's controls work: the Filters button opens it again, and its arrow closes it.
   */
  @Test
  fun `the Filters page is not restored, and the search works after it`() {
    val model = model()
    val restoring = StateRestorationTester(compose)
    restoring.setContent { Window { SearchControls(model, {}) } }
    compose.waitUntil(5_000) { model.options.value.isSettled && model.answer.value != Answer.Searching }
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
    restoring.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("filters-page").assertDoesNotExist()
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("back").performClick()
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("filters-page").assertDoesNotExist() }.isSuccess }
  }

  @Test
  fun `Escape closes the page`() {
    open(model())
    compose.onNodeWithTag("filters-page").performKeyInput { pressKey(Key.Escape) }
    compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("filters-page").assertDoesNotExist() }.isSuccess }
  }

  @Test
  fun `an album's page leaves out Albums, which the page fixes`() {
    open(model(SearchScope.Album("al")))
    compose.onNodeWithTag("widget-people").assertExists()
    compose.onNodeWithTag("widget-albums").assertDoesNotExist()
  }

  @Test
  fun `at one and a half times the text the grid has two columns`() {
    open(model(), fontScale = 1.5f)
    val people = bounds("widget-people")
    val places = bounds("widget-places")
    // People Small and Places Medium both span the two columns.
    assertEquals(312.dp, people.right - people.left)
    assertEquals(312.dp, places.right - places.left)
    assertTrue(places.top > people.bottom)
  }

  /**
   * Given a search by words, when the Text widget's menu opens, then File name and Description are greyed and the menu says why, in
   * the picker's words; without a search by words, then all three can be chosen and nothing is said.
   */
  @Test
  fun `during a search by words the Text widget's menu says why file name and description are greyed`() {
    val model = model(state = SearchState().submit("bike"))
    open(model)
    compose.onNodeWithTag("widget-text").performScrollTo()
    compose.onNodeWithTag("widget-text-input", useUnmergedTree = true).performClick()
    compose.onNodeWithTag("text-input-FileName").assertIsNotEnabled()
    compose.onNodeWithTag("text-input-Description").assertIsNotEnabled()
    compose.onNodeWithTag("text-input-Photo").assertIsEnabled()
    compose.onNodeWithTag("text-input-hint").assertTextEquals("With a search active, file name and description don't apply")

    compose.runOnIdle { model.update { it.clearQuery() } }
    compose.waitForIdle()
    compose.onNodeWithTag("text-input-FileName").assertIsEnabled()
    compose.onNodeWithTag("text-input-hint").assertDoesNotExist()
  }
}
