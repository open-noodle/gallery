package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.SearchSettings
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetSize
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The Filters page's edit mode (iOS `FiltersEditTests`): moving, resizing, hiding and
 * restoring widgets, the quick filters, the long-press menu, Reset, leaving edit mode, and the settings every change is saved in.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class FiltersEditTest {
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

  private val back = BackOrder()
  private var settings = Settings()

  private fun model() =
    SearchModel(SearchScope.Photos(), LibraryServer(), scope, de.opennoodle.gallery.core.rest.search.SearchState(), settings, "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))

  @Composable
  private fun Window(content: @Composable () -> Unit) = ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current), LocalBackOrder provides back) {
      GalleryTheme { content() }
    }
  }

  private fun open(model: SearchModel = model(), edit: Boolean = true): SearchModel {
    compose.setContent { Window { SearchControls(model, {}) } }
    compose.waitUntil(5_000) { model.options.value.isSettled && model.answer.value != Answer.Searching }
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
    if (edit) edit()
    return model
  }

  private fun edit() {
    compose.onNodeWithTag("filters-edit").performClick()
    compose.onNodeWithTag("hide-people").assertExists()
    compose.onNodeWithTag("filters-show").assertDoesNotExist()
    compose.onNodeWithTag("filters-edit").assertDoesNotExist()
  }

  private fun editing() = runCatching { compose.onNodeWithTag("filters-done").assertExists() }.isSuccess

  private fun gone(tag: String) = compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag(tag).assertDoesNotExist() }.isSuccess }

  private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag).getBoundsInRoot()

  private fun stored() = SearchLayout.read(settings.state.value.search.searchLayout)

  private fun state(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

  /** In the window's pixels (mdpi: one a dp). */
  private fun DpRect.centre() = Offset(((left + right) / 2).value, ((top + bottom) / 2).value)

  /**
   * Holds [from] past the hold, carries it to [to] in steps, waits there for the gap, and lets go. While a finger holds something the
   * page runs every frame, so the clock is moved by hand until it lets go.
   */
  private fun carry(from: Offset, to: Offset, hold: Long = 300) {
    compose.mainClock.autoAdvance = false
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { down(from) }
    compose.mainClock.advanceTimeBy(hold)
    val steps = 12
    for (i in 1..steps) {
      compose.onAllNodes(isRoot()).onFirst().performTouchInput { moveTo(from + (to - from) * (i / steps.toFloat())) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.mainClock.advanceTimeBy(400)
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { up() }
    compose.mainClock.advanceTimeBy(500)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
  }

  // ---- Moving

  @Test
  fun `a widget held and carried below Places lands where the gap was, and the page keeps that order`() {
    open()
    val people = bounds("widget-people")
    val places = bounds("widget-places")
    carry(people.centre(), Offset(places.left.value + 40f, places.bottom.value + 60f))
    val now = bounds("widget-people")
    assertTrue("People landed below Places: ${now.top} after ${places.bottom}", now.top > bounds("widget-places").bottom)
    assertEquals("When moved into People's place", people.left, bounds("widget-when").left)
    assertEquals(SearchWidgetId.When, stored().drawn { true }.first().id)
    compose.onNodeWithTag("filters-done").performClick()
    assertTrue(bounds("widget-people").top > bounds("widget-places").bottom)
  }

  @Test
  fun `a quick swipe on a widget scrolls the page and lifts nothing`() {
    open()
    val top = bounds("widget-places").top
    compose.onNodeWithTag("widget-places").performTouchInput { swipeUp(durationMillis = 80) }
    compose.waitForIdle()
    assertTrue("the page scrolled", bounds("widget-places").top < top - 40.dp)
    compose.onNodeWithTag("filters-lifted").assertDoesNotExist()
    assertNull("nothing was saved", settings.state.value.search.searchLayout)
    assertTrue(editing())
  }

  // ---- Resizing

  /**
   * Given When's handle, when a finger comes down 12 dp in and up from its touch square (inside the widget, clear of every −) and drags
   * right, then the handle takes it: the size label shows, and the widget is Medium (#1425; iOS `HandleReach`).
   */
  @Test
  fun `a handle takes a touch a little in from its square`() {
    open()
    val square = bounds("resize-when")
    val start = Offset(square.left.value - 12f, square.top.value - 12f)
    compose.mainClock.autoAdvance = false
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { down(start) }
    for (i in 1..10) {
      compose.onAllNodes(isRoot()).onFirst().performTouchInput { moveTo(start + Offset(4f * i, 0f)) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.onNodeWithTag("filters-size-label").assertTextContains("Medium · 4×2")
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { up() }
    compose.mainClock.advanceTimeBy(500)
    compose.mainClock.autoAdvance = true
    gone("filters-size-label")
    assertEquals("Medium, 4 by 2", state("resize-when"))
  }

  @Test
  fun `When's handle dragged right becomes Medium with its size label, a tap steps to the next size, and TalkBack adjusts it`() {
    open()
    assertEquals("Small, 2 by 2", state("resize-when"))
    val small = bounds("widget-when")
    val handle = bounds("resize-when").centre()
    compose.mainClock.autoAdvance = false
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { down(handle) }
    for (i in 1..10) {
      compose.onAllNodes(isRoot()).onFirst().performTouchInput { moveTo(handle + Offset(4f * i, 0f)) }
      compose.mainClock.advanceTimeBy(32)
    }
    // Mid-resize: the label says what it will be.
    compose.onNodeWithTag("filters-size-label").assertTextContains("Medium · 4×2")
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { up() }
    compose.mainClock.advanceTimeBy(500)
    compose.mainClock.autoAdvance = true
    gone("filters-size-label")
    assertEquals("Medium, 4 by 2", state("resize-when"))
    assertTrue(bounds("widget-when").right - bounds("widget-when").left > (small.right - small.left) * 1.8f)
    assertEquals(WidgetSize.Medium, stored().drawn { true }.first { it.id == SearchWidgetId.When }.size)
    compose.onNodeWithTag("resize-when").performClick()
    compose.waitForIdle()
    assertEquals("a tap steps to Large", "Large, 4 by 4", state("resize-when"))
    compose.onNodeWithTag("resize-when").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
    compose.waitForIdle()
    assertEquals("Tile, 1 by 1", state("resize-when"))
  }

  // ---- Hiding, restoring, Reset

  @Test
  fun `a widget's minus hides it into Hidden with an Undo toast, and its plus brings it back at the end at its default size`() {
    open()
    compose.onNodeWithTag("hide-camera").performClick()
    gone("widget-camera")
    assertEquals(listOf(SearchWidgetId.Camera), stored().hiddenIds { true })
    compose.onNodeWithText("Camera hidden").assertExists()
    compose.onNodeWithTag("toast-action").performClick()
    compose.waitUntil(5_000) { stored().hiddenIds { true }.isEmpty() }
    compose.onNodeWithTag("widget-camera").assertExists()
    assertNull("Undo stores what was there: nothing", settings.state.value.search.searchLayout)

    compose.onNodeWithTag("hide-tags").performClick()
    gone("widget-tags")
    compose.mainClock.advanceTimeBy(5_000)
    compose.onNodeWithTag("restore-tags").performScrollTo().performClick()
    compose.onNodeWithTag("widget-tags").assertExists()
    compose.onNodeWithTag("restore-tags").assertDoesNotExist()
    val last = stored().drawn { true }.last()
    assertEquals(SearchWidgetId.Tags, last.id)
    assertEquals(SearchWidgetId.Tags.descriptor.defaultSize, last.size)
  }

  @Test
  fun `Reset layout asks first, brings back the first-run layout and quick filters, and offers Undo`() {
    open()
    compose.onNodeWithTag("hide-tags").performClick()
    compose.onNodeWithTag("quick-remove-when").performClick()
    compose.onNodeWithTag("resize-people").performClick()
    compose.waitForIdle()
    val arranged = stored()
    // The toast of the hide has gone (4 s).
    compose.mainClock.advanceTimeBy(5_000)
    compose.onNodeWithTag("filters-reset").performScrollTo().performClick()
    compose.onNodeWithTag("confirm").assertTextContains("Reset").performClick()
    compose.waitUntil(5_000) { stored().drawn { true } == SearchWidget.defaultLayout }
    assertEquals(SearchWidget.defaultQuick, stored().quickIds)
    compose.onNodeWithText("Layout reset").assertExists()
    compose.onNodeWithTag("toast-action").performClick()
    compose.waitUntil(5_000) { stored().widgets == arranged.widgets && stored().quick == arranged.quick }
  }

  // ---- Quick filters

  @Test
  fun `the quick filters are arranged until the bar is full, then an add is refused, said in red, and saves nothing`() {
    open()
    compose.onNodeWithTag("quick-remove-places").performClick()
    compose.onNodeWithTag("quick-add").performClick()
    for (added in listOf("favorites", "tags", "camera")) compose.onNodeWithTag("quick-add-$added").performScrollTo().performClick()
    compose.onNodeWithTag("filters-quick-full").assertTextContains("Up to 5. Remove one to add another.")
    assertEquals(listOf(SearchWidgetId.People, SearchWidgetId.When, SearchWidgetId.Favorites, SearchWidgetId.Tags, SearchWidgetId.Camera), stored().quickIds)
    val saved = settings.state.value.search.searchLayout
    compose.onNodeWithTag("quick-add-text").performScrollTo().performClick()
    compose.onNodeWithTag("filters-quick-full").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
    assertEquals(saved, settings.state.value.search.searchLayout)
    // The bar under the page shows them.
    compose.onNodeWithTag("filters-done").performClick()
    compose.onNodeWithTag("filters-show").performClick()
    gone("filters-page")
    for (shown in listOf("people", "when", "favorites", "tags", "camera")) compose.onNodeWithTag("quick-$shown").assertExists()
    compose.onNodeWithTag("quick-places").assertDoesNotExist()
  }

  @Test
  fun `a quick filter held and carried along the row moves there`() {
    open()
    // Off the −, which covers the icon's top start.
    val people = bounds("quick-edit-people").centre() + Offset(8f, 8f)
    val places = bounds("quick-edit-places").centre() + Offset(18f, 8f)
    carry(people, places)
    assertEquals(listOf(SearchWidgetId.When, SearchWidgetId.Places, SearchWidgetId.People), stored().quickIds)
  }

  @Test
  fun `holding a quick filter opens the Filters page in edit mode`() {
    val model = model()
    compose.setContent { Window { SearchControls(model, {}) } }
    compose.waitUntil(5_000) { model.options.value.isSettled }
    compose.onNodeWithTag("quick-people").performTouchInput { longClick() }
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("hide-people").assertExists()
  }

  // ---- The long-press menu

  @Test
  fun `a widget's menu hides it, changes its size in place, adds it to the bar, and enters edit mode`() {
    open(edit = false)
    compose.onNodeWithTag("widget-favorites").performScrollTo().performTouchInput { longClick() }
    compose.onNodeWithTag("menu-size").performClick()
    compose.onNodeWithTag("menu-size-strip").assertTextContains("Strip · 2×1").performClick()
    compose.waitUntil(5_000) { stored().drawn { true }.first { it.id == SearchWidgetId.Favorites }.size == WidgetSize.Strip }
    compose.onNodeWithTag("widget-favorites").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-bar").assertTextContains("Add to search bar").performClick()
    compose.waitUntil(5_000) { SearchWidgetId.Favorites in stored().quickIds }
    compose.onNodeWithTag("widget-favorites").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-hide").performClick()
    gone("widget-favorites")
    compose.onNodeWithTag("widget-people").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-edit").performClick()
    compose.onNodeWithTag("hide-people").assertExists()
    compose.onNodeWithTag("restore-favorites").performScrollTo().assertExists()
    // A long press opened no picker and toggled nothing.
    compose.onNodeWithTag("picker-people").assertDoesNotExist()
  }

  @Test
  fun `with a full bar, the menu's Add to search bar is greyed`() {
    settings = Settings(SearchSettings(searchLayout = SearchLayout.defaults.copy(quick = listOf("people", "when", "places", "tags", "camera")).text))
    open(edit = false)
    compose.onNodeWithTag("widget-favorites").performScrollTo().performTouchInput { longClick() }
    compose.onNodeWithTag("menu-bar").assertIsNotEnabled()
  }

  @Test
  fun `a long press dragged on before letting go closes the menu and carries the widget in edit mode`() {
    open(edit = false)
    val people = bounds("widget-people")
    val places = bounds("widget-places")
    carry(people.centre(), Offset(places.left.value + 40f, places.bottom.value + 60f), hold = 700)
    compose.onNodeWithTag("widget-menu").assertDoesNotExist()
    assertTrue(editing())
    assertEquals(SearchWidgetId.When, stored().drawn { true }.first().id)
  }

  // ---- Leaving edit mode

  @Test
  fun `edit mode is left by the tick, a tap on empty space, Escape and Back, and a tap on a widget changes nothing`() {
    val model = open()
    compose.onNodeWithTag("widget-favorites").performScrollTo().performClick()
    assertTrue("a tap on a widget changes nothing", editing())
    assertEquals(false, model.state.value.filters.favoritesOnly)
    compose.onNodeWithTag("filters-done").performClick()
    compose.onNodeWithTag("filters-edit").assertExists()

    edit()
    // Beside the last row's two tiles: nothing there.
    val untagged = bounds("widget-untagged")
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { click(Offset(330f, ((untagged.top + untagged.bottom) / 2).value)) }
    compose.onNodeWithTag("filters-edit").assertExists()

    edit()
    compose.onNodeWithTag("filters-page").performKeyInput { pressKey(Key.Escape) }
    compose.onNodeWithTag("filters-edit").assertExists()
    compose.onNodeWithTag("filters-page").assertExists()

    edit()
    runBlocking { back.go(flowOf(BackGesture(1f))) }
    compose.waitForIdle()
    compose.onNodeWithTag("filters-edit").assertExists()
    compose.onNodeWithTag("filters-page").assertExists()
  }

  @Test
  fun `Back in the middle of a drag neither leaves edit mode nor closes the page`() {
    open()
    val people = bounds("widget-people").centre()
    compose.mainClock.autoAdvance = false
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { down(people) }
    compose.mainClock.advanceTimeBy(300)
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { moveBy(Offset(0f, 30f)) }
    compose.mainClock.advanceTimeBy(32)
    compose.onNodeWithTag("filters-lifted").assertExists()
    runBlocking { back.go(flowOf(BackGesture(1f))) }
    compose.mainClock.advanceTimeBy(100)
    assertTrue(editing())
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { up() }
    compose.mainClock.advanceTimeBy(500)
    compose.mainClock.autoAdvance = true
  }

  // ---- TalkBack

  @Test
  fun `TalkBack moves a widget earlier and hears where it went`() {
    open()
    val actions = compose.onNodeWithTag("widget-favorites").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
    assertEquals(listOf("Move earlier", "Move later", "Move to start", "Move to end", "Hide"), actions.map { it.label })
    compose.runOnIdle { actions.first().action() }
    compose.waitForIdle()
    assertEquals(3, stored().drawn { true }.indexOfFirst { it.id == SearchWidgetId.Favorites } + 1)
    compose.onNode(SemanticsMatcher("announces the position") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() == "Favorites, position 3 of 12" }).assertExists()
  }
}
