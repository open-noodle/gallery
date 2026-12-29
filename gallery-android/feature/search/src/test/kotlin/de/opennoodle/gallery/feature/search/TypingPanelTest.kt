package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.Squares
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.rest.search.AlbumFilter
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.SearchRecent
import de.opennoodle.gallery.core.rest.search.SearchRecents
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TypingModel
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
import de.opennoodle.gallery.ui.timeline.overview.LocalTimelineDrag
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/**
 * Typing's screen (iOS `TypingPanel`, Bench `TypingTests`): the panel while the field has the focus, on the quick filters until
 * something is typed, the rows a filter or a recent comes from, the tokens, Backspace in empty text,
 * Return, and the lists typing follows only while the panel shows.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class TypingPanelTest {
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

  private val server = LibraryServer()
  private val back = BackOrder()

  private fun model(scope: SearchScope = SearchScope.Photos(), state: SearchState = SearchState()) =
    SearchModel(scope, server, work, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))

  @Composable
  private fun Window(content: @Composable () -> Unit) = ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(
      LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current), LocalBackOrder provides back,
    ) { GalleryTheme { content() } }
  }

  private fun show(model: SearchModel, typing: TypingModel, selected: Int = 0, policy: MotionPolicy = MotionPolicy.Reduced, onClose: () -> Unit = {}) {
    compose.setContent {
      Window { CompositionLocalProvider(LocalMotionPolicy provides policy) { SearchControls(model, onClose, selected = selected, typing = typing) } }
    }
    compose.waitUntil(5_000) { model.options.value.people != null && model.options.value.countries != null }
  }

  private fun type() = compose.onNodeWithTag("search-field").performClick()

  // Typing with a recent search to list.
  private fun remembering() = TypingModel(work).apply { restore(SearchRecents(listOf(SearchRecent(query = Query.Text("dogs"))))) }

  private fun row(id: String) = compose.onNodeWithTag("typing-$id")

  @Test fun `the field opens typing, the panel stands with no row of prefixes on the quick filters while nothing is typed, and suggestions take their place`() {
    val model = model()
    val typing = remembering()
    show(model, typing)
    compose.onNodeWithTag("search-quick-bar").assertExists()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    type()
    compose.onNodeWithTag("search-typing").assertExists()
    for (c in "@#/>") compose.onNodeWithTag("search-prefix-$c").assertDoesNotExist()
    val panel = compose.onNodeWithTag("search-typing").getBoundsInRoot()
    val bar = compose.onNodeWithTag("search-quick-bar").getBoundsInRoot()
    val field = compose.onNodeWithTag("search-bar").getBoundsInRoot()
    assertTrue("panel ${panel.bottom}, bar ${bar.top} to ${bar.bottom}, field ${field.top}", panel.bottom <= bar.top && bar.bottom <= field.top)
    compose.onNodeWithTag("search-field").performTextInput("k")
    compose.waitUntil(5_000) { typing.text.value == "k" }
    compose.onNodeWithTag("search-quick-bar").assertDoesNotExist()
    compose.onNodeWithTag("search-field").performKeyInput { pressKey(Key.Backspace) }
    compose.waitUntil(5_000) { typing.text.value == "" }
    compose.onNodeWithTag("search-quick-bar").assertExists()
    compose.onNodeWithTag("search-typing").assertExists()
  }

  @Test fun `with nothing asked or typed the round button leaves search in one tap, with anything it hides the keyboard`() {
    val model = model()
    val typing = TypingModel(work)
    var closed = 0
    show(model, typing) { closed++ }
    type()
    compose.onNodeWithTag("search-hide-keyboard").assertDoesNotExist()
    // Something typed: the keyboard goes and the search stays.
    compose.onNodeWithTag("search-field").performTextInput("k")
    compose.waitUntil(5_000) { typing.text.value == "k" }
    compose.onNodeWithTag("search-close").assertDoesNotExist()
    compose.onNodeWithTag("search-hide-keyboard").performClick()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    // A filter on: the same.
    compose.runOnIdle {
      typing.type("")
      model.update { it.minRating(3) }
    }
    type()
    compose.waitUntil(5_000) { model.state.value.filters.minRating == 3 }
    compose.onNodeWithTag("search-close").assertDoesNotExist()
    compose.onNodeWithTag("search-hide-keyboard").performClick()
    assertEquals("search stayed open", 0, closed)
    compose.runOnIdle { model.update { SearchState() } }
    type()
    compose.onNodeWithTag("search-close").performClick()
    assertEquals(1, closed)
  }

  @Test fun `a toggle flips from above the keyboard and typing stays, a picker and the Filters page close typing first`() {
    val model = model()
    model.prefs { it.copy(searchLayout = layout("people", "favorites", "when")) }
    show(model, remembering())
    type()
    compose.onNodeWithTag("quick-favorites").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.favoritesOnly }
    compose.onNodeWithTag("search-typing").assertExists()
    compose.onNodeWithTag("quick-people").performClick()
    compose.onNodeWithTag("picker-people").assertExists()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    compose.onNodeWithTag("search-field").assertIsNotFocused()
  }

  @Test fun `the Filters button closes typing and opens the Filters page`() {
    show(model(), TypingModel(work))
    type()
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("filters-page").assertExists()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
  }

  private fun bar() = compose.onNodeWithTag("search-bar").getBoundsInRoot()

  /** Back, as the sheet and the page close; a finger that throws the sheet down ends the same way. */
  private fun closes(tag: String, close: () -> Unit) {
    compose.onNodeWithTag(tag).assertExists()
    close()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }
    compose.waitForIdle()
  }

  private fun goBack() = compose.runOnIdle { runBlocking { back.go(flowOf(BackGesture(1f))) } }

  private fun pullDown(tag: String) = compose.onNodeWithTag(tag).performTouchInput { swipe(Offset(centerX, 20f), Offset(centerX, height - 1f), 100) }

  /** Given typing open, when a filter opened from above the keyboard closes, however it does, then typing is open again. */
  @Test fun `a filter opened from the keyboard gives it back, whether something was picked or it was pulled down`() {
    val model = model()
    val typing = TypingModel(work)
    model.prefs { it.copy(searchLayout = layout("people", "favorites", "when")) }
    show(model, typing)
    type()
    for (close in listOf(::goBack, { pullDown("picker-when") })) {
      compose.onNodeWithTag("quick-when").performClick()
      compose.waitForIdle()
      assertFalse("the picker has the screen", typing.isOpen.value)
      closes("picker-when") { close() }
      compose.onNodeWithTag("search-field").assertIsFocused()
      assertTrue(typing.isOpen.value)
    }
    compose.onNodeWithTag("quick-when").performClick()
    compose.onNodeWithTag("range-ThisYear").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.date != null }
    closes("picker-when", ::goBack)
    compose.onNodeWithTag("search-field").assertIsFocused()
    // The Filters page too, but not while a picker over it closes.
    compose.onNodeWithTag("search-filters").performClick()
    compose.onNodeWithTag("widget-people").performClick()
    closes("picker-people", ::goBack)
    compose.onNodeWithTag("search-field").assertIsNotFocused()
    closes("filters-page", ::goBack)
    compose.onNodeWithTag("search-field").assertIsFocused()
  }

  @Test fun `a filter opened with the keyboard down leaves it down`() {
    val model = model()
    val typing = TypingModel(work)
    model.prefs { it.copy(searchLayout = layout("people", "favorites", "when")) }
    show(model, typing)
    // Not even when typing was open before.
    type()
    compose.runOnIdle { typing.finish() }
    compose.waitUntil(5_000) { !typing.isOpen.value }
    compose.onNodeWithTag("quick-when").performClick()
    closes("picker-when", ::goBack)
    compose.onNodeWithTag("search-field").assertIsNotFocused()
    compose.onNodeWithTag("search-filters").performClick()
    closes("filters-page", ::goBack)
    compose.onNodeWithTag("search-field").assertIsNotFocused()
  }

  /** Given a filter opened from above the keyboard, when it starts to leave, then the keyboard is asked for at once, not once it has gone. */
  @Test fun `the keyboard is asked for while the filter still leaves`() {
    val model = model()
    model.prefs { it.copy(searchLayout = layout("when")) }
    show(model, TypingModel(work), policy = MotionPolicy(false))
    type()
    for ((button, leaving) in listOf("quick-when" to "picker-when", "search-filters" to "filters-page")) {
      compose.onNodeWithTag(button).performClick()
      compose.waitForIdle()
      compose.onNodeWithTag("search-field").assertIsNotFocused()
      compose.mainClock.autoAdvance = false
      goBack()
      repeat(2) { compose.mainClock.advanceTimeByFrame() }
      compose.onNodeWithTag(leaving).assertExists()
      compose.onNodeWithTag("search-field").assertIsFocused()
      compose.mainClock.autoAdvance = true
      compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(leaving)).fetchSemanticsNodes().isEmpty() }
      compose.waitForIdle()
      compose.onNodeWithTag("search-field").assertIsFocused()
    }
  }

  @Test fun `the field goes down and up with the keyboard as a filter opens and closes`() {
    val model = model()
    model.prefs { it.copy(searchLayout = layout("when")) }
    show(model, TypingModel(work))
    val down = bar()
    fun follows(vararg heights: Int) = heights.forEach { height ->
      keyboard(height)
      assertEquals("keyboard $height", height.toFloat(), (down.bottom - bar().bottom).value, 1f)
    }
    type()
    follows(300)
    compose.onNodeWithTag("quick-when").performClick()
    follows(200, 0)
    closes("picker-when", ::goBack)
    follows(0, 100, 300)
  }

  private fun keyboard(height: Int) {
    compose.runOnIdle {
      val insets = android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, height)).build()
      compose.activity.window.decorView.dispatchApplyWindowInsets(insets)
    }
    compose.waitForIdle()
  }

  @Test fun `with photos selected the quick filters stay away and the round button hides the keyboard`() {
    show(model(), remembering(), selected = 2)
    type()
    compose.onNodeWithTag("search-typing").assertExists()
    compose.onNodeWithTag("search-quick-bar").assertDoesNotExist()
    compose.onNodeWithTag("search-close").assertDoesNotExist()
    compose.onNodeWithTag("search-hide-keyboard").assertExists()
  }

  @Test @Config(qualifiers = "w640dp-h220dp-land-mdpi") fun `without the room for them the quick filters leave the field whole`() {
    show(model(), TypingModel(work))
    compose.onNodeWithTag("search-quick-bar").assertDoesNotExist()
    assertEquals(56f, compose.onNodeWithTag("search-bar").getBoundsInRoot().height.value, 1f)
  }

  @Test fun `with nothing to list there is no card, and typing is open all the same`() {
    val typing = TypingModel(work)
    show(model(), typing)
    type()
    compose.onNodeWithTag("search-close").assertExists()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    assertTrue(typing.isOpen.value)
    compose.onNodeWithTag("search-field").performTextInput("kyoto")
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("search-typing")).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test fun `@ lists only people, one tapped is a token, the text empties, typing stays open, Backspace in empty text takes it away`() {
    val model = model()
    val typing = TypingModel(work)
    show(model, typing)
    type()
    compose.onNodeWithTag("search-field").performTextInput("@")
    compose.waitUntil(5_000) { typing.text.value == "@" }
    row("people:person:a1").assertExists()
    row("tags:t1").assertDoesNotExist()
    row("smart").assertDoesNotExist()
    row("people:person:a1").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.people.map { it.name } == listOf("Anna") }
    compose.waitForIdle()
    assertEquals("", typing.text.value)
    compose.onNodeWithTag("search-hide-keyboard").assertExists()
    compose.onNodeWithTag("search-token-people-person:a1").assertExists()
    // The first Backspace selects the last token and takes nothing; the second takes it away.
    compose.onNodeWithTag("search-field").performKeyInput { pressKey(Key.Backspace) }
    compose.waitForIdle()
    compose.onNodeWithTag("search-token-people-person:a1").assertIsSelected()
    assertEquals(listOf("Anna"), model.state.value.filters.people.map { it.name })
    compose.onNodeWithTag("search-field").performKeyInput { pressKey(Key.Backspace) }
    compose.waitUntil(5_000) { model.state.value.filters.people.isEmpty() }
    compose.onNodeWithTag("search-token-people-person:a1").assertDoesNotExist()
    compose.onNodeWithTag("search-close").assertExists()
    assertTrue("typing stays open", typing.isOpen.value)
  }

  @Test fun `Backspace in typed text deletes a letter and takes no token`() {
    val model = model(state = SearchState().place(PlacePick("Japan")))
    val typing = TypingModel(work)
    show(model, typing)
    type()
    compose.onNodeWithTag("search-field").performTextInput("ky")
    compose.waitUntil(5_000) { typing.text.value == "ky" }
    compose.onNodeWithTag("search-field").performKeyInput { pressKey(Key.Backspace) }
    compose.waitUntil(5_000) { typing.text.value == "k" }
    compose.onNodeWithTag("search-field").performKeyInput { pressKey(Key.Backspace) }
    compose.waitUntil(5_000) { typing.text.value == "" }
    compose.waitForIdle()
    assertEquals("Japan stays", PlacePick("Japan"), model.state.value.filters.place)
  }

  @Test fun `Return applies the one exact name, whose row shows the hint, else photos that look like the text`() {
    val model = model()
    val typing = TypingModel(work)
    show(model, typing)
    type()
    compose.onNodeWithTag("search-field").performTextInput("kyoto")
    val kyoto = "places:Japan\u001FKyoto"
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("typing-$kyoto")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNode(hasTestTag("typing-return") and hasAnyAncestor(hasTestTag("typing-$kyoto")), useUnmergedTree = true).assertExists()
    row("smart").assertExists()
    compose.onNode(hasTestTag("typing-return") and hasAnyAncestor(hasTestTag("typing-smart")), useUnmergedTree = true).assertDoesNotExist()
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { model.state.value.filters.place == PlacePick("Japan", city = "Kyoto") }
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    type()
    compose.onNodeWithTag("search-field").performTextInput("dogs")
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitUntil(5_000) { model.state.value.query == Query.Text("dogs") }
    assertEquals("the place stayed", "Kyoto", model.state.value.filters.place?.city)
  }

  @Test fun `a prefix with nothing exact runs nothing on Return`() {
    val model = model()
    val typing = TypingModel(work)
    show(model, typing)
    type()
    compose.onNodeWithTag("search-field").performTextInput("@fam")
    compose.waitUntil(5_000) { typing.text.value == "@fam" }
    compose.onNodeWithTag("search-field").performImeAction()
    compose.waitForIdle()
    assertEquals(SearchState(), model.state.value)
    compose.onNodeWithTag("search-hide-keyboard").assertExists()
  }

  @Test fun `a token is selected by a tap and taken away by a second, or by its close`() {
    val anna = PersonPick("person:a1", "Anna", "a1", "user-person")
    val model = model(state = SearchState().submit("dogs").copy(filters = SearchState().filters.copy(people = listOf(anna))))
    show(model, TypingModel(work))
    compose.onNodeWithTag("search-token").performClick()
    compose.onNodeWithTag("search-token").assertIsSelected()
    assertEquals(Query.Text("dogs"), model.state.value.query)
    compose.onNodeWithTag("search-token").performClick()
    compose.waitUntil(5_000) { model.state.value.query == Query.None }
    compose.onNodeWithTag("search-token-people-person:a1").assertIsNotSelected()
    compose.onNodeWithTag("search-token-people-person:a1-remove").performClick()
    compose.waitUntil(5_000) { model.state.value.filters.people.isEmpty() }
  }

  @Test fun `an album page's own album is no token, the filters set on it are`() {
    val filters = SearchState().filters.copy(album = AlbumFilter.InAlbum, favoritesOnly = true)
    val album = model(scope = SearchScope.Album("al"), state = SearchState().copy(filters = filters))
    compose.setContent { Window { SearchControls(album, {}, typing = TypingModel(work)) } }
    compose.onNodeWithTag("search-token-favorites-on").assertExists()
    compose.onNodeWithTag("search-token-albums-album").assertDoesNotExist()
  }

  @Test fun `Back closes the keyboard first and keeps the tokens`() {
    val model = model(state = SearchState().submit("dogs"))
    show(model, TypingModel(work))
    type()
    compose.onNodeWithTag("search-hide-keyboard").assertExists()
    compose.runOnIdle { runBlocking { back.go(flowOf(BackGesture(1f))) } }
    compose.onNodeWithTag("search-hide-keyboard").assertDoesNotExist()
    compose.onNodeWithTag("search-close").assertExists()
    assertEquals(Query.Text("dogs"), model.state.value.query)
  }

  /**
   * Given a search over a page's photos with the keyboard up, when a finger scrolls the photos, which can be touched above what
   * stands on the keyboard, then typing closes, and the filter and what is typed stay; on the suggestions it closes nothing.
   */
  @Test fun `a finger that scrolls the photos closes typing and keeps what is typed and the filters`() {
    val model = model(state = SearchState().let { it.copy(filters = it.filters.copy(favoritesOnly = true)) })
    val typing = TypingModel(work)
    val overview = OverviewState()
    val none = OverviewTiles { ready ->
      Tiles(work, BitmapGraphics, { emptyList() }, { _, _, _ -> awaitCancellation() }, BitmapGraphics::hash, Squares(BitmapGraphics), Dispatchers.Unconfined, { 0 }, 1, onReady = ready)
    }
    compose.setContent {
      Window {
        CompositionLocalProvider(LocalTimelineDrag provides typing::scrolled) {
          Box(Modifier.fillMaxSize()) {
            TimelineLayers(overview, null, none, none, "all", Modifier.fillMaxSize().testTag("photos")) { Box(Modifier.fillMaxSize().clickable { }) }
            SearchControls(model, {}, typing = typing)
          }
        }
      }
    }
    compose.waitUntil(5_000) { model.options.value.people != null }
    type()
    compose.onNodeWithTag("search-field").performTextInput("anna")
    compose.waitUntil(5_000) { typing.text.value == "anna" }
    val panel = compose.onNodeWithTag("search-typing").getBoundsInRoot()
    compose.onNodeWithTag("search-typing").performTouchInput { down(center); repeat(5) { moveBy(Offset(0f, -20f)) }; up() }
    compose.waitForIdle()
    compose.onNodeWithTag("search-typing").assertExists()
    compose.onNodeWithTag("photos").performTouchInput {
      down(Offset(centerX, panel.top.toPx() - 8f))
      repeat(5) { moveBy(Offset(0f, -20f)) }
      up()
    }
    compose.waitForIdle()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    compose.onNodeWithTag("search-close").assertExists()
    assertEquals("anna", typing.text.value)
    assertTrue(model.state.value.filters.favoritesOnly)
    // And a tap on the field goes on from there.
    type()
    compose.onNodeWithTag("search-typing").assertExists()
    assertEquals("anna", typing.text.value)
  }

  @Test fun `a photo that opens closes typing, which stays closed after it, with what is typed and the filters`() {
    val model = model(state = SearchState().let { it.copy(filters = it.filters.copy(favoritesOnly = true)) })
    val typing = TypingModel(work)
    var photo by mutableStateOf(false)
    compose.setContent {
      Window {
        PhotoPutsKeyboardAway(typing) { photo }
        SearchControls(model, {}, typing = typing)
      }
    }
    compose.waitUntil(5_000) { model.options.value.people != null }
    type()
    compose.onNodeWithTag("search-field").performTextInput("anna")
    compose.waitUntil(5_000) { typing.text.value == "anna" }
    compose.onNodeWithTag("search-typing").assertExists()
    for (open in listOf(true, false)) {
      compose.runOnIdle { photo = open }
      compose.waitForIdle()
      compose.onNodeWithTag("search-typing").assertDoesNotExist()
      compose.onNodeWithTag("search-close").assertExists()
    }
    assertEquals("anna", typing.text.value)
    assertTrue(model.state.value.filters.favoritesOnly)
    // And a tap on the field goes on from there.
    type()
    compose.onNodeWithTag("search-typing").assertExists()
  }

  @Test fun `before typing, the recent searches, one tapped comes back, Clear empties them`() {
    val model = model()
    val typing = TypingModel(work)
    val kept = mutableListOf<SearchRecents>()
    typing.keep = { kept += it }
    val zoe = PersonPick("person:z9", "Zoe", "z9", "user-person")
    typing.restore(
      SearchRecents(listOf(SearchRecent(query = Query.Text("dogs")), SearchRecent(SearchState().filters.copy(people = listOf(zoe))))),
    )
    show(model, typing)
    type()
    compose.onNodeWithText("Recent").assertExists()
    row("recent-0").assertExists()
    compose.onNodeWithText("“dogs”").assertExists()
    compose.onNodeWithText("Zoe").assertExists()
    row("recent-0").performClick()
    compose.waitUntil(5_000) { model.state.value.query == Query.Text("dogs") }
    compose.onNodeWithTag("search-hide-keyboard").performClick()
    model.update { SearchState() }
    compose.waitUntil(5_000) { model.state.value == SearchState() }
    type()
    compose.onNodeWithTag("search-recent-clear").performClick()
    compose.waitUntil(5_000) { typing.recents.value.searches.isEmpty() }
    compose.onNodeWithText("Recent").assertDoesNotExist()
    assertTrue(kept.last().searches.isEmpty())
  }

  @Test fun `the lists typing moves to are followed only while the panel shows, by one reader at most`() {
    val model = model()
    val typing = TypingModel(work)
    val now = AtomicInteger()
    var most = 0
    typing.lists = flow {
      most = maxOf(most, now.incrementAndGet())
      try {
        emit(emptyList())
        awaitCancellation()
      } finally {
        now.decrementAndGet()
      }
    }
    show(model, typing)
    assertEquals("nothing followed before typing", 0, now.get())
    repeat(3) {
      type()
      compose.waitUntil(5_000) { now.get() == 1 }
      compose.onNodeWithTag("search-close").performClick()
      compose.waitUntil(5_000) { now.get() == 0 }
    }
    assertEquals("never two at once", 1, most)
    assertFalse(typing.isOpen.value)
  }
}
