package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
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
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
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
 * The Filters page (mockup `#s2`; search spec 4.3, 10.4) on a 360 × 800 phone, light and dark and at 1.5 times the text: the first-run
 * layout with People, When and Rating on, and the page's bar, Clear and "Show N photos".
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class FiltersPicturesTest {
  @get:Rule val compose = createComposeRule()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = scope.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = Unit
  }

  private val anna = PersonPick("person:a1", "Anna", "a1", "user-person")

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(
    name: String, state: SearchState = SearchState(), dark: Boolean = false, fontScale: Float = 1f, editing: Boolean = false,
    /** What a finger does before the picture, with the clock moved by hand. */
    finger: (() -> Unit)? = null,
  ) {
    val model = SearchModel(SearchScope.Photos(), LibraryServer(), scope, state, Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))
    compose.mainClock.autoAdvance = true
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(dark) then DeviceConfigurationOverride.FontScale(fontScale)) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              Box(Modifier.size(360.dp, 800.dp).background(MaterialTheme.colorScheme.surface).testTag("window")) {
                SearchControls(model, {}, Modifier.fillMaxSize(), filtersOpened = true, filtersEditing = editing)
              }
            }
          }
        }
      }
    }
    compose.waitUntil(10_000) { model.options.value.isSettled && model.answer.value != Answer.Searching }
    compose.waitForIdle()
    if (finger != null) {
      compose.mainClock.autoAdvance = false
      finger()
    }
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
    if (finger != null) {
      compose.onAllNodes(isRoot()).onFirst().performTouchInput { up() }
      compose.mainClock.advanceTimeBy(500)
      compose.mainClock.autoAdvance = true
    }
    model.close()
  }

  private fun centre(tag: String) = compose.onNodeWithTag(tag).getBoundsInRoot().let { Offset(((it.left + it.right) / 2).value, ((it.top + it.bottom) / 2).value) }

  /** People held up and carried half-way down Places: the lifted copy over the gap (mockup `#s3`). */
  private val drag = {
    val from = centre("widget-people")
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { down(from) }
    compose.mainClock.advanceTimeBy(300)
    for (i in 1..8) {
      compose.onAllNodes(isRoot()).onFirst().performTouchInput { moveTo(from + Offset(30f * i / 8, 150f * i / 8)) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.mainClock.advanceTimeBy(300)
  }

  /** When's handle dragged to the right edge: Medium, with its size label. */
  private val resize = {
    val from = centre("resize-when")
    compose.onAllNodes(isRoot()).onFirst().performTouchInput { down(from) }
    for (i in 1..10) {
      compose.onAllNodes(isRoot()).onFirst().performTouchInput { moveTo(from + Offset(4f * i, 0f)) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.mainClock.advanceTimeBy(300)
  }

  private val active = SearchState().togglePerson(anna).date(DateFilter.Year(2024)).minRating(3)

  @Test fun page() = picture("filters", active)

  @Test fun pageDark() = picture("filters-dark", active, dark = true)

  @Test fun pageLargeText() = picture("filters-font-150", active, fontScale = 1.5f)

  @Test fun pageIdle() = picture("filters-idle")

  @Test fun editMode() = picture("filters-edit", active, editing = true)

  @Test fun editModeDark() = picture("filters-edit-dark", active, dark = true, editing = true)

  @Test fun editModeLargeText() = picture("filters-edit-font-150", active, fontScale = 1.5f, editing = true)

  @Test fun editModeDrag() = picture("filters-edit-drag", editing = true, finger = drag)

  @Test fun editModeDragDark() = picture("filters-edit-drag-dark", editing = true, dark = true, finger = drag)

  @Test fun editModeResize() = picture("filters-edit-resize", editing = true, finger = resize)
}
