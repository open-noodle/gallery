package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The field and ✕ at the bottom of a phone (mockup 10.1), light and dark, and at 1.5 times the text, before any answer. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchPicturesTest {
  @get:Rule val compose = createComposeRule()

  // Nothing runs: the field is drawn as it is before an answer.
  private val scope = CoroutineScope(Job()).also { it.cancel() }

  @After
  fun end() = scope.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) = Unit
  }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, dark: Boolean = false, fontScale: Float = 1f, width: androidx.compose.ui.unit.Dp = 360.dp) {
    val model = SearchModel(SearchScope.Album("a"), NoServer, scope, SearchState(), Settings(), "me", MutableStateFlow(true), timing = SearchTiming(0, 0))
    compose.setContent {
      DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(dark) then DeviceConfigurationOverride.FontScale(fontScale)) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              Surface(Modifier.size(width, 200.dp).testTag("window"), color = MaterialTheme.colorScheme.surface) {
                Box(Modifier.fillMaxSize()) {
                  SearchCount(model, null, Modifier.padding(16.dp))
                  SearchBar(model, {}, Modifier.align(Alignment.BottomCenter))
                }
              }
            }
          }
        }
      }
    }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Test fun bar() = picture("bar")

  @Test fun barDark() = picture("bar-dark", dark = true)

  @Test fun barLargeText() = picture("bar-font-150", fontScale = 1.5f)

  /** A tablet's width: the field keeps its 480 dp at the foot's centre, alone there now that the steady bar leaves while searching (D2). */
  @Test @Config(qualifiers = "w800dp-h1280dp-mdpi")
  fun barTablet() = picture("bar-tablet", width = 800.dp)

  private object NoServer : de.opennoodle.gallery.core.rest.search.SearchServer {
    override suspend fun capabilities() = error("not asked")
    override suspend fun options(params: de.opennoodle.gallery.core.rest.search.SearchParams, dimensions: Set<de.opennoodle.gallery.core.rest.search.SearchDimension>) = error("not asked")
    override suspend fun fallbackOptions(params: de.opennoodle.gallery.core.rest.search.SearchParams) = error("not asked")
    override suspend fun fallbackCities(params: de.opennoodle.gallery.core.rest.search.SearchParams, country: String) = error("not asked")
    override suspend fun timeBuckets(params: de.opennoodle.gallery.core.rest.search.SearchParams, order: de.opennoodle.gallery.core.rest.search.SearchOrder, byUpload: Boolean) = error("not asked")
    override suspend fun timeBucket(params: de.opennoodle.gallery.core.rest.search.SearchParams, month: String, order: de.opennoodle.gallery.core.rest.search.SearchOrder, byUpload: Boolean) = error("not asked")
    override suspend fun smart(params: de.opennoodle.gallery.core.rest.search.SearchParams, page: Int, order: de.opennoodle.gallery.core.rest.search.SearchOrder, size: Int) = error("not asked")
    override suspend fun metadata(params: de.opennoodle.gallery.core.rest.search.SearchParams, page: Int, order: de.opennoodle.gallery.core.rest.search.SearchOrder, size: Int) = error("not asked")
    override suspend fun statistics(params: de.opennoodle.gallery.core.rest.search.SearchParams): Int? = error("not asked")
  }
}
