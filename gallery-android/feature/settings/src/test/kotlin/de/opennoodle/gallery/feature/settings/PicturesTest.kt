package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.model.BarOffers
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, size: DpSize = DpSize(412.dp, 915.dp), dark: Boolean = false, fontScale: Float = 1f, language: String = "en", wide: Boolean = false, grid: Boolean = false, bar: Boolean = false) {
    compose.setContent {
      DeviceConfigurationOverride(
        DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
          DeviceConfigurationOverride.Locales(LocaleList(language)) then
          DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
      ) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalHaptics provides Haptics(null)) {
            GalleryTheme(AppSettings(primaryColor = "Green", colorfulInterface = !dark).themeSettings) {
              Box(Modifier.testTag("window")) {
                val settings = AppSettings(theme = if (dark) ThemeChoice.Dark else ThemeChoice.System, primaryColor = "Green")
                if (bar) {
                  BarScreen(settings.copy(bar = listOf("People", "Albums")), BarOffers(spaces = true, cleanup = false, trash = true), false, {}, {})
                } else if (grid) {
                  PhotoGridScreen(settings.photoGrid, true, {}, {})
                } else if (wide) {
                  SettingsScreen({}, {}, beside = true, section = Route.PreferenceSettings) { PreferencesScreen(settings, true, {}, null, dynamicColors = true, onBar = {}) }
                } else {
                  PreferencesScreen(settings, true, {}, {}, dynamicColors = true, onBar = {})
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

  @Test fun preferences() = picture("preferences")

  @Test fun preferencesDark() = picture("preferences-dark", dark = true)

  @Test fun preferencesRightToLeft() = picture("preferences-rtl", language = "ar")

  @Test fun preferencesLargestFont() = picture("preferences-font-200", fontScale = 2f, language = "de")

  @Test fun twoPanes() = picture("two-panes", DpSize(1280.dp, 800.dp), wide = true)

  @Test fun photoGrid() = picture("photo-grid", grid = true)

  @Test fun navigationBar() = picture("navigation-bar", DpSize(412.dp, 1400.dp), bar = true)

  @Test fun navigationBarDark() = picture("navigation-bar-dark", DpSize(412.dp, 1400.dp), dark = true, bar = true)

  @Test fun photoGridLargestFont() = picture("photo-grid-font-200", fontScale = 2f, language = "de", grid = true)
}
