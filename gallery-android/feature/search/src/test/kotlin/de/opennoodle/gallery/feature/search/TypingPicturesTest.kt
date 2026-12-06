package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.SearchRecent
import de.opennoodle.gallery.core.rest.search.SearchRecents
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchScopeEntry
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.standard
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
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The typing panel on a 360 × 800 phone (mockup `#t1`, `#type`, `#t2`, `#t4`; search spec 4.4, 10.4), light and dark, and at 1.5 times
 * the text: before typing (recents, recently opened), "kyto" typed (top hit, filters, albums, photos that look like), and the field's
 * tokens. The keyboard is not drawn: the panel stands on the field.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class TypingPicturesTest {
  @get:Rule val compose = createComposeRule()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = scope.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = Unit
  }

  private val anna = PersonPick("person:a1", "Anna", "a1", "user-person")

  private val entries = listOf(
    SearchScopeEntry(SearchScope.Album("al1", "Kyoto in autumn"), "Kyoto in autumn", 214, color = 0xC75B39),
    SearchScopeEntry(SearchScope.Space("sp1", "Family"), "Family", 1_208, color = 0x3F6FB5),
    SearchScopeEntry(SearchScope.Album("al2", "Kyoto trip 2019"), "Kyoto trip 2019", 88, color = 0x5B8C4A),
    SearchScopeEntry(SearchScope.Album("al3", "Summer 2024"), "Summer 2024", 412, color = 0xD9A441),
  )

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, state: SearchState = SearchState(), typed: String? = "", dark: Boolean = false, fontScale: Float = 1f) {
    val model = SearchModel(SearchScope.Photos(), LibraryServer(), scope, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))
    val typing = TypingModel(scope).apply {
      actions = TypingAction.standard
      lists = flowOf(entries)
      restore(
        SearchRecents(
          listOf(
            SearchRecent(query = Query.Text("dogs on the beach")),
            SearchRecent(SearchState().filters.copy(people = listOf(anna), date = DateFilter.Year(2024))),
            SearchRecent(SearchState().filters.copy(place = PlacePick("Japan", city = "Kyoto"), favoritesOnly = true)),
          ),
          opened = listOf(SearchScope.Album("al1"), SearchScope.Space("sp1")),
        ),
      )
    }
    compose.mainClock.autoAdvance = true
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(dark) then DeviceConfigurationOverride.FontScale(fontScale)) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              val colors = MaterialTheme.colorScheme
              Box(Modifier.size(360.dp, 800.dp).background(Brush.verticalGradient(listOf(colors.tertiaryContainer, colors.primaryContainer))).testTag("window")) {
                SearchControls(model, {}, {}, {}, Modifier.fillMaxSize(), typing = typing)
              }
            }
          }
        }
      }
    }
    compose.waitUntil(10_000) { model.options.value.isSettled && model.answer.value != Answer.Searching }
    if (typed != null) {
      compose.onNodeWithTag("search-field").performClick()
      if (typed.isNotEmpty()) compose.onNodeWithTag("search-field").performTextInput(typed)
      compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("search-typing")).fetchSemanticsNodes().isNotEmpty() && typing.scopes.value.isNotEmpty() }
    }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
    model.close()
  }

  @Test fun beforeTyping() = picture("typing-empty")

  @Test fun beforeTypingDark() = picture("typing-empty-dark", dark = true)

  @Test fun beforeTypingLargeText() = picture("typing-empty-font-150", fontScale = 1.5f)

  @Test fun typed() = picture("typing-kyto", typed = "kyto")

  @Test fun typedDark() = picture("typing-kyto-dark", typed = "kyto", dark = true)

  @Test fun typedLargeText() = picture("typing-kyto-font-150", typed = "kyto", fontScale = 1.5f)

  private val tokens = SearchState().togglePerson(anna).place(PlacePick("Japan", city = "Kyoto")).submit("temple")

  @Test fun tokens() = picture("typing-tokens", tokens, typed = null)

  @Test fun tokensDark() = picture("typing-tokens-dark", tokens, typed = null, dark = true)

  @Test fun tokensTyping() = picture("typing-tokens-open", tokens, typed = "#")
}
