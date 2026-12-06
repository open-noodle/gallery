package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TypingModel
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The scope pill (slice 21h; Android search spec 4.7, table 1; 10.4): it shows on an album's, a space album's and a space's page, with
 * the page's name until a token stands beside it or the text is large, and a tap types `/` and opens typing. Elsewhere there is none.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class ScopePillTest {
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

  private fun model(scope: SearchScope, state: SearchState = SearchState()) =
    SearchModel(scope, LibraryServer(), work, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))

  private fun show(model: SearchModel, typing: TypingModel = TypingModel(work), fontScale: Float = 1f, names: @Composable (SearchScope) -> String? = { "Trip" }) {
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        val density = LocalDensity.current
        CompositionLocalProvider(
          LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current), LocalBackOrder provides BackOrder(),
          LocalDensity provides Density(density.density, fontScale), LocalSearchScopeName provides names,
        ) { GalleryTheme { SearchControls(model, {}, typing = typing) } }
      }
    }
  }

  private fun name(text: String) = compose.onNode(hasText(text) and hasTestTag("search-scope-name"), useUnmergedTree = true)

  @Test
  fun `on an album it names the album, and a tap types slash and opens typing on the albums and spaces`() {
    val typing = TypingModel(work)
    show(model(SearchScope.Album("al")), typing)
    name("Trip").assertExists()
    compose.onNodeWithTag("search-scope").assertContentDescriptionEquals("Trip")
    compose.onNodeWithTag("search-typing").assertDoesNotExist()
    compose.onNodeWithTag("search-scope").performClick()
    compose.waitUntil(5_000) { typing.text.value == "/" }
    compose.onNodeWithTag("search-typing").assertExists()
  }

  @Test
  fun `a space album and a space have one too, a space by its own word while its name is not known`() {
    show(model(SearchScope.Space("sp")), names = { null })
    name("Space").assertExists()
  }

  @Test
  fun `a space album has one`() {
    show(model(SearchScope.SpaceAlbum("al")))
    name("Trip").assertExists()
  }

  private fun none(scope: SearchScope) {
    show(model(scope))
    compose.waitForIdle()
    assertEquals("$scope", 0, compose.onAllNodes(hasTestTag("search-scope")).fetchSemanticsNodes().size)
  }

  @Test
  fun `the Library has none`() = none(SearchScope.Photos())

  @Test
  fun `a person's page has none`() = none(SearchScope.PersonalPerson("p"))

  @Test
  fun `a list page has none`() = none(SearchScope.Favorites)

  @Test
  fun `once a token stands beside it, only its symbol shows, and TalkBack still reads its name`() {
    show(model(SearchScope.Album("al"), SearchState().place(PlacePick("Japan", city = "Kyoto"))))
    compose.onNodeWithTag("search-scope").assertExists().assertContentDescriptionEquals("Trip")
    name("Trip").assertDoesNotExist()
  }

  @Test
  fun `at large text only its symbol shows`() {
    show(model(SearchScope.Album("al")), fontScale = 1.5f)
    compose.onNodeWithTag("search-scope").assertExists()
    name("Trip").assertDoesNotExist()
  }
}
