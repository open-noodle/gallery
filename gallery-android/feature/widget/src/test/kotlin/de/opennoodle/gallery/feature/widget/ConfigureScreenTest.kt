package de.opennoodle.gallery.feature.widget

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class ConfigureScreenTest {
  @get:Rule val compose = createComposeRule()

  private var settings by mutableStateOf(WidgetSettings())
  private var done = 0
  private var back = 0
  private val ready = ConfigureState.Ready(listOf("Hiking", "Winter in the mountains", "Zürich").mapIndexed { i, name -> AlbumRow(id(i + 1), name) })

  private fun show(
    state: ConfigureState = ready, size: DpSize = DpSize(412.dp, 915.dp), dark: Boolean = false, fontScale: Float = 1f, language: String = "en",
  ) = compose.setContent {
    DeviceConfigurationOverride(
      DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
        DeviceConfigurationOverride.Locales(LocaleList(language)) then
        DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
    ) {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalHaptics provides Haptics(null)) {
          GalleryTheme { ConfigureScreen(state, settings, { settings = it }, { done++ }, { back++ }, Modifier.testTag("window")) }
        }
      }
    }
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  @Test
  fun `one of all photos, favorites and the albums is chosen`() {
    show()
    node("all").assertIsSelected()
    for ((tag, choice) in listOf("favorites" to PhotoChoice.Favorites, "album:Zürich" to PhotoChoice.Album(id(3)), "all" to PhotoChoice.All)) {
      node(tag).performClick()
      assertEquals(choice, settings.choice)
      for (other in listOf("all", "favorites", "album:Hiking", "album:Zürich")) if (other == tag) node(other).assertIsSelected() else node(other).assertIsNotSelected()
    }
  }

  @Test
  fun `the name is shown where there is one`() {
    show()
    node("show-name").assertIsNotEnabled()
    node("album:Hiking").performClick()
    node("show-name").assertIsEnabled().assertIsOff().performClick()
    node("show-name").assertIsOn()
    assertEquals(WidgetSettings(PhotoChoice.Album(id(1)), showName = true), settings)
    node("all").performClick()
    node("show-name").assertIsNotEnabled()
    assertEquals("and comes back with another album", true, settings.showName)
  }

  @Test
  fun `saved, or left as it was`() {
    show()
    node("done").performClick()
    assertEquals(1 to 0, done to back)
    compose.onNodeWithContentDescription("Back").performClick()
    assertEquals(1 to 1, done to back)
  }

  @Test
  fun `an album that is gone is all photos`() {
    settings = WidgetSettings(PhotoChoice.Album(id(9)), true)
    show()
    node("all").assertIsSelected()
    node("show-name").assertIsNotEnabled()
  }

  @Test
  fun `signed out, the widget is added all the same`() {
    show(ConfigureState.SignedOut)
    node("signed-out").assertIsDisplayed()
    node("all").assertDoesNotExist()
    node("done").performClick()
    assertEquals(1, done)
  }

  @Test
  fun `the albums are read`() {
    show(ConfigureState.Loading)
    compose.onNodeWithContentDescription("Loading").assertIsDisplayed()
    node("done").assertDoesNotExist()
  }

  @Test
  fun `in a small window with large type everything is reached`() {
    show(size = DpSize(320.dp, 480.dp), fontScale = 2f, language = "de")
    for (tag in listOf("all", "favorites", "album:Hiking", "album:Zürich", "show-name")) {
      node("choices").performScrollToNode(hasTestTag(tag))
      node(tag).assertIsDisplayed()
    }
    node("done").assertIsDisplayed()
  }

  @Test
  fun `what is known decides the state`() {
    fun album(n: Int, name: String) = Album(id(n), name, "", 0, 0, null, false, AlbumOrder.NewestFirst, 1, null, null, null, null, false)
    assertEquals(ConfigureState.SignedOut, configureState(false, listOf(album(1, "a"))))
    assertEquals(ConfigureState.Loading, configureState(true, null))
    val state = configureState(true, listOf(album(1, "b"), album(2, "C"), album(3, "a"))) as ConfigureState.Ready
    assertEquals(listOf("a", "b", "C"), state.albums.map { it.name })
    assertEquals("ab c", (configureState(true, listOf(album(1, "a\u202Eb\nc"))) as ConfigureState.Ready).albums.single().name)
    assertTrue((configureState(true, emptyList()) as ConfigureState.Ready).albums.isEmpty())
  }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String) {
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    node("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Test fun picture() { settings = WidgetSettings(PhotoChoice.Album(id(2)), true); show(); picture("configure") }
  @Test fun pictureDark() { show(dark = true); picture("configure-dark") }
  @Test fun pictureRightToLeft() { settings = WidgetSettings(PhotoChoice.Favorites); show(language = "ar"); picture("configure-rtl") }
  @Test fun pictureLargestFont() { settings = WidgetSettings(PhotoChoice.Favorites); show(fontScale = 2f, language = "de"); picture("configure-font-200") }
  @Test fun pictureTablet() { show(size = DpSize(1280.dp, 800.dp)); picture("configure-tablet") }
  @Test fun pictureSignedOut() { show(ConfigureState.SignedOut); picture("configure-signed-out") }
}
