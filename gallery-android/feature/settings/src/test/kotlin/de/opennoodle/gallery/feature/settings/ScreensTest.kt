package de.opennoodle.gallery.feature.settings

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeMode
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.Haptic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** `preference_settings/`, `nav_setting_test.dart`, `settings.page.dart`, `advanced_settings.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class ScreensTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var settings by mutableStateOf(AppSettings())
  private var hasSpaces by mutableStateOf(true)
  private lateinit var view: View

  @Composable
  private fun Host(dark: Boolean = false, content: @Composable () -> Unit) {
    DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(dark)) {
      view = LocalView.current
      ProvideStrings(rememberStringsLoader()) { CompositionLocalProvider(LocalHaptics provides Haptics(view)) { GalleryTheme(content = content) } }
    }
  }

  private fun preferences(dark: Boolean = false, dynamic: Boolean = true) = compose.setContent {
    Host(dark) { PreferencesScreen(settings, hasSpaces, { settings = it(settings) }, {}, dynamicColors = dynamic) }
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

  private fun assertGone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  @Test
  fun `the theme follows the system until it is chosen, and starts from what is on screen`() {
    preferences()
    node("theme-system").assertIsOn()
    assertGone("theme-dark")
    node("theme-system").performClick().assertIsOff()
    assertEquals(ThemeChoice.Light, settings.theme)
    node("theme-dark").assertIsOff().performClick().assertIsOn()
    assertEquals(ThemeChoice.Dark, settings.theme)
    node("theme-system").performClick()
    assertEquals(ThemeChoice.System, settings.theme)
  }

  @Test
  fun `in the dark it starts from dark`() {
    preferences(dark = true)
    node("theme-system").performClick()
    assertEquals(ThemeChoice.Dark, settings.theme)
  }

  @Test
  fun `a color has a name, one is chosen, and choosing one leaves the system's`() {
    preferences()
    node("color:Indigo").assertIsSelected().assertContentDescriptionEquals("Indigo")
    node("color:SlateGray").assertContentDescriptionEquals("Slate gray")
    node("dynamic").performClick().assertIsOn()
    node("color:Indigo").assertIsNotSelected()
    node("color:Green").performClick().assertIsSelected()
    assertEquals(AppSettings(primaryColor = "Green"), settings)
    assertEquals(ColorPreset.Green, settings.themeSettings.preset)
    node("dynamic").assertIsOff()
  }

  @Test
  fun `before Android 12 the system has no color to offer, and one chosen on another device is not missed`() {
    settings = AppSettings(dynamicColor = true, primaryColor = "Pink")
    preferences(dynamic = false)
    assertGone("dynamic")
    node("color:Pink").assertIsSelected()
  }

  @Test
  fun `Spaces in the dock only with a server that has spaces`() {
    hasSpaces = false
    preferences()
    assertGone("spaces-in-dock")
    hasSpaces = true
    node("spaces-in-dock").assertIsOn().performClick().assertIsOff()
    assertFalse(settings.spacesInDock)
  }

  @Test
  fun `the other switches`() {
    preferences()
    node("colorful").assertIsOn().performClick()
    assertFalse(settings.colorfulInterface)
    assertFalse(settings.themeSettings.colorful)
    node("haptics").assertIsOn().performClick()
    assertFalse(settings.haptics)
    assertEquals(Haptic.ToggleOff.constant(), shadowOf(view).lastHapticFeedbackPerformed())
  }

  @Test
  fun `a color or theme of another version is the default`() {
    assertEquals(ColorPreset.Indigo, AppSettings(primaryColor = "Chartreuse").themeSettings.preset)
    assertEquals(
      listOf(ThemeMode.System, ThemeMode.Light, ThemeMode.Dark), ThemeChoice.entries.map { AppSettings(theme = it).themeSettings.mode },
    )
  }

  // The list

  private var section by mutableStateOf<Route?>(null)
  private var beside by mutableStateOf(false)
  private val opened = mutableListOf<Route>()

  private fun list() = compose.setContent {
    Host {
      SettingsScreen({}, {
        opened += it
        section = it
      }, beside = beside, section = section) { androidx.compose.material3.Text("detail $it") }
    }
  }

  @Test
  fun `in one pane an entry opens its page`() {
    list()
    for (tag in listOf("preferences", "photo-grid", "language", "advanced", "device-index", "logs")) node(tag).performClick()
    assertGone("detail")
    assertEquals("every page has an entry", Route.sections, opened.toSet())
  }

  @Test
  fun `in two panes the first section is there, and a tap shows another`() {
    beside = true
    list()
    compose.onNodeWithText("detail PreferenceSettings").assertIsDisplayed()
    node("preferences").assertIsSelected()
    node("logs").performClick().assertIsSelected()
    node("preferences").assertIsNotSelected()
    compose.onNodeWithText("detail Logs").assertIsDisplayed()
  }

  @Test
  fun `read-only mode has a switch, for whoever cannot hold a picture`() {
    var locked by mutableStateOf(false)
    val actions = object : AdvancedActions by nothing {
      override fun setReadOnly(on: Boolean) {
        locked = on
      }
    }
    compose.setContent { Host { AdvancedScreen(AdvancedState(LogLevel.Info, "", emptyMap<String, List<CustomHeader>>(), null, readOnly = locked), actions, {}) } }
    node("read-only-switch").assertIsOff().performClick().assertIsOn()
    assertTrue(locked)
  }

  private val nothing = object : AdvancedActions {
    override fun setLevel(level: LogLevel) = Unit
    override fun originOf(address: String): String? = null
    override fun saved(address: String) = address.substringAfter('@').substringBefore('?')
    override fun openHeaders(origin: String) = Unit
    override fun importCertificate(origin: String, file: android.net.Uri, password: String) = Unit
    override fun useInstalledCertificate(origin: String, alias: String) = Unit
    override fun removeCertificate() = Unit
    override fun setReadOnly(on: Boolean) = Unit
  }

  // What the system keeps of a form

  /** Shows [content], lets [edit] change it, and shows it again as after a process death. The values that were kept between. */
  private fun restored(content: @Composable () -> Unit, edit: () -> Unit): String {
    var registry by mutableStateOf(SaveableStateRegistry(null) { true })
    var shown by mutableStateOf(true)
    compose.setContent { Host { CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { if (shown) content() } } }
    edit()
    val saved = compose.runOnIdle { registry.performSave() }
    compose.runOnIdle { shown = false }
    compose.runOnIdle {
      registry = SaveableStateRegistry(saved) { true }
      shown = true
    }
    compose.waitForIdle()
    // A state is kept by its value.
    return saved.values.flatten().joinToString { "${(it as? MutableState<*>)?.value ?: it}" }
  }

  @Test
  fun `the value of a header is kept by the app and not by the system`() {
    val headers = listOf(CustomHeader("CF-Access-Client-Secret", "hunter2"), CustomHeader("X-Other", "hunter2b"))
    val saved = restored({ HeadersScreen("https://nas:443", headers, {}, {}) }) { node("header-value:1").performTextReplacement("hunter2c") }
    assertFalse(saved, "hunter2" in saved)
    node("header-name:0").assert(hasText("CF-Access-Client-Secret"))
    node("header-value:0").assert(hasText("hunter2"))
    node("header-value:1").assert(hasText("hunter2b"))
  }

  @Test
  fun `nor is the password in an address`() {
    val saved = restored({ AdvancedScreen(AdvancedState(LogLevel.Info, "", emptyMap<String, List<CustomHeader>>(), null), nothing, {}) }) {
      node("for-server").performTextReplacement("https://me:hunter2@nas.lan?key=hunter2")
    }
    assertFalse(saved, "hunter2" in saved)
    node("for-server").assert(hasText("nas.lan"))
  }

  // Licenses

  @Test
  fun `the licenses are listed and lead to their text`() {
    val licenses = License.parse("a:b\t1\tApache 2\thttps://a\nbroken\nc:d\t2\tMIT\t\n")
    assertEquals(listOf(License("a:b", "1", "Apache 2", "https://a"), License("c:d", "2", "MIT", "")), licenses)
    val seen = mutableListOf<String>()
    compose.setContent { Host { LicensesScreen(licenses, { seen += it }, {}) } }
    compose.onNodeWithText("a:b 1").performClick()
    compose.onNodeWithText("c:d 2").performClick()
    assertEquals(listOf("https://a"), seen)
  }

  // Photo grid (`asset_list_settings`)

  private fun photoGrid() = compose.setContent {
    Host { PhotoGridScreen(settings.photoGrid, hasSpaces, { edit -> settings = settings.copy(photoGrid = edit(settings.photoGrid)) }, {}) }
  }

  @Test
  fun `the grid's switches are what appendix C says, and each changes its own`() {
    photoGrid()
    node("storage-indicator").assertIsOn().performClick().assertIsOff()
    node("space-badges").assertIsOn().performClick().assertIsOff()
    node("smooth-scrubbing").assertIsOff().performClick().assertIsOn()
    node("day-headings").assertIsOff().performClick().assertIsOn()
    val grid = settings.photoGrid
    assertEquals(listOf(false, false, true, true), listOf(grid.storageIndicator, grid.spaceBadges, grid.smoothScrubbing, grid.dayHeadings))
    assertEquals(4, grid.tilesPerRow)
  }

  @Test
  fun `tiles per row is two to six and forgets the density two fingers chose`() {
    settings = settings.copy(photoGrid = settings.photoGrid.copy(density = 5))
    photoGrid()
    node("tiles-per-row").performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
    assertEquals(6, settings.photoGrid.tilesPerRow)
    assertEquals(null, settings.photoGrid.density)
    node("tiles-per-row").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    assertEquals(2, settings.photoGrid.tilesPerRow)
  }

  @Test
  fun `a server without spaces has no icons to switch`() {
    hasSpaces = false
    photoGrid()
    assertGone("space-badges")
  }
}
