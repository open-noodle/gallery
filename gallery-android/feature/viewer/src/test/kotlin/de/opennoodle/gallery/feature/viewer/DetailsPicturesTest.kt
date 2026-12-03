package de.opennoodle.gallery.feature.viewer

import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.TimeZone

/** Every state of the details sheet, light and dark, right to left, at twice the font, on a tablet and lying. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class DetailsPicturesTest {
  @get:Rule val compose = createComposeRule()

  @Before fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, details: FakeDetails, photo: de.opennoodle.gallery.core.api.AssetDetails = photo(1), size: DpSize = DpSize(412.dp, 1400.dp), dark: Boolean = false, fontScale: Float = 1f, language: String = "en") {
    compose.setContent {
      DeviceConfigurationOverride(
        DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
          DeviceConfigurationOverride.Locales(LocaleList(language)) then
          DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
      ) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
            GalleryTheme {
              Box(Modifier.testTag("window").fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) { PhotoDetails(photo, details) }
              }
            }
          }
        }
      }
    }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/details-$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun full(online: Boolean = true) = FakeDetails(online = online).apply {
    info.value = PhotoInfo(
      photo(1).ref.remote!!, me, "Hannah", exif(description = "Evening at the lake, before the storm came over the hills.", rating = 4), listOf(album("Summer 2024")),
      emptyList(),
    )
    people = listOf(Person(PersonRef(id("ann")), "Ann", LocalDate.of(2020, 1, 15)), Person(PersonRef(id("ben")), "Benjamin Alexander"), Person(PersonRef(id("x")), ""))
    tags = PhotoTags.Known(listOf(Tag(id("a"), "trip/summer"), Tag(id("b"), "Family"), Tag(id("c"), "lake")))
  }

  @Test fun own() = picture("own", full())
  @Test fun ownDark() = picture("own-dark", full(), dark = true)
  @Test fun ownRightToLeft() = picture("own-rtl", full(), language = "ar")
  @Test fun ownLargestFont() = picture("own-font-200", full(), fontScale = 2f, language = "de", size = DpSize(412.dp, 2600.dp))
  @Test fun ownTablet() = picture("own-tablet", full(), size = DpSize(420.dp, 1300.dp))
  @Test fun offline() = picture("offline", full(online = false).apply { tags = PhotoTags.Failed(AppError.Unreachable) })

  @Test fun others() = picture(
    "others",
    FakeDetails().apply {
      info.value = info(exif(description = "Their words", rating = 3), owner = id("hannah"))
      tags = PhotoTags.Known(listOf(Tag(id("a"), "trip/summer")))
    },
    photo(1, owner = id("hannah")),
  )

  @Test fun empty() = picture("empty", FakeDetails(preferences = UserPreferences()).apply { info.value = info(exif(at = null, zone = null).let { e -> de.opennoodle.gallery.core.api.PhotoExif(takenAt = e.takenAt) }) })

  @Test fun loading() = picture("loading", FakeDetails())

  @Test fun onlyOnThisPhone() = picture("device", FakeDetails(), photo(3, owner = null, remote = false, device = true))
}
