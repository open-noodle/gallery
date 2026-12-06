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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.TagPick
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * The quick bar idle and active, and each picker at its half stop over the photos, on a 360 × 800 phone (mockup `#live`, `#s1`; search
 * spec 10.4), light and dark, and at 1.5 times the text.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class PickerPicturesTest {
  @get:Rule val compose = createComposeRule()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = scope.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = Unit
  }

  private val anna = PersonPick("person:a1", "Anna", "a1", "user-person")
  private val ben = PersonPick("person:b1", "Ben", "b1", "user-person")

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, state: SearchState = SearchState(), opened: SearchWidgetId? = null, dark: Boolean = false, fontScale: Float = 1f) {
    val model = SearchModel(SearchScope.Photos(), LibraryServer(), scope, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))
    compose.mainClock.autoAdvance = true
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(dark) then DeviceConfigurationOverride.FontScale(fontScale)) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              val colors = MaterialTheme.colorScheme
              // The photos stand in as a soft wash, as the mockup's coloured squares do.
              Box(Modifier.size(360.dp, 800.dp).background(Brush.verticalGradient(listOf(colors.tertiaryContainer, colors.primaryContainer))).testTag("window")) {
                SearchControls(model, {}, {}, {}, Modifier.fillMaxSize(), opened = opened)
              }
            }
          }
        }
      }
    }
    compose.waitUntil(10_000) { model.options.value.isSettled && model.answer.value != Answer.Searching }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
    model.close()
  }

  private val active = SearchState().copy(filters = SearchState().filters.copy(people = listOf(anna, ben), date = DateFilter.Year(2024), minRating = 3))

  @Test fun quickBar() = picture("quick-bar")

  @Test fun quickBarDark() = picture("quick-bar-dark", dark = true)

  @Test fun quickBarLargeText() = picture("quick-bar-font-150", fontScale = 1.5f)

  @Test fun quickBarActive() = picture("quick-bar-active", active)

  @Test fun quickBarActiveDark() = picture("quick-bar-active-dark", active, dark = true)

  @Test fun quickBarActiveLargeText() = picture("quick-bar-active-font-150", active, fontScale = 1.5f)

  private val annaChosen = SearchState().togglePerson(anna)

  @Test fun people() = picture("picker-people", annaChosen, SearchWidgetId.People)

  @Test fun peopleDark() = picture("picker-people-dark", annaChosen, SearchWidgetId.People, dark = true)

  @Test fun peopleLargeText() = picture("picker-people-font-150", annaChosen, SearchWidgetId.People, fontScale = 1.5f)

  private val june = SearchState().date(DateFilter.Month(2024, 6))

  @Test fun whenPicker() = picture("picker-when", june, SearchWidgetId.When)

  @Test fun whenPickerDark() = picture("picker-when-dark", june, SearchWidgetId.When, dark = true)

  @Test fun whenPickerLargeText() = picture("picker-when-font-150", june, SearchWidgetId.When, fontScale = 1.5f)

  private val kyoto = SearchState().place(PlacePick("Japan", city = "Kyoto"))

  @Test fun places() = picture("picker-places", kyoto, SearchWidgetId.Places)

  @Test fun placesDark() = picture("picker-places-dark", kyoto, SearchWidgetId.Places, dark = true)

  private val tagged = SearchState().toggleTag(TagPick("t2", "family"))

  @Test fun tags() = picture("picker-tags", tagged, SearchWidgetId.Tags)

  @Test fun tagsDark() = picture("picker-tags-dark", tagged, SearchWidgetId.Tags, dark = true)

  @Test fun text() = picture("picker-text", SearchState(), SearchWidgetId.Text)

  @Test fun textDark() = picture("picker-text-dark", SearchState(), SearchWidgetId.Text, dark = true)
}
