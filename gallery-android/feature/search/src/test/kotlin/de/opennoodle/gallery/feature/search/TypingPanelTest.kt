package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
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
 * Typing's screen (iOS `TypingPanel`, Bench `TypingTests`): the panel in the quick bar's place
 * while the field has the focus and there is something to list, the rows a filter or a recent comes from, the tokens, Backspace in empty text,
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

  private fun show(model: SearchModel, typing: TypingModel) {
    compose.setContent { Window { SearchControls(model, {}, typing = typing) } }
    compose.waitUntil(5_000) { model.options.value.people != null && model.options.value.countries != null }
  }

  private fun type() = compose.onNodeWithTag("search-field").performClick()

  private fun row(id: String) = compose.onNodeWithTag("typing-$id")

  @Test fun `the field opens typing, the panel stands where the bar was with no row of prefixes, and hiding the keyboard brings the bar back`() {
    val model = model()
    show(model, TypingModel(work).apply { restore(SearchRecents(listOf(SearchRecent(query = Query.Text("dogs"))))) })
    compose.onNodeWithTag("search-quick-bar").assertExists()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    type()
    compose.onNodeWithTag("search-typing").assertExists()
    compose.onNodeWithTag("search-quick-bar").assertDoesNotExist()
    compose.onNodeWithText("“dogs”").assertExists()
    for (c in "@#/>") compose.onNodeWithTag("search-prefix-$c").assertDoesNotExist()
    compose.onNodeWithTag("search-close").assertDoesNotExist()
    compose.onNodeWithTag("search-hide-keyboard").performClick()
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    compose.onNodeWithTag("search-quick-bar").assertExists()
    compose.onNodeWithTag("search-close").assertExists()
  }

  @Test fun `with nothing to list there is no card, and typing is open all the same`() {
    val typing = TypingModel(work)
    show(model(), typing)
    type()
    compose.onNodeWithTag("search-hide-keyboard").assertExists()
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
    compose.onNodeWithTag("search-hide-keyboard").assertExists()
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
      compose.onNodeWithTag("search-hide-keyboard").performClick()
      compose.waitUntil(5_000) { now.get() == 0 }
    }
    assertEquals("never two at once", 1, most)
    assertFalse(typing.isOpen.value)
  }
}
