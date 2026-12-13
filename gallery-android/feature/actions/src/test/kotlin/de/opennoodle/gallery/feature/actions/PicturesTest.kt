package de.opennoodle.gallery.feature.actions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The bar, its sheet and its questions in the setups of AGENTS.md: dark, right to left, the largest font, a tablet, lying, offline. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h2000dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  private val phone = DpSize(412.dp, 915.dp)
  private val lying = DpSize(915.dp, 412.dp)
  private val tablet = DpSize(1280.dp, 800.dp)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  private val mixed = listOf(Photo(), Photo(owner = OTHER), Photo(device = true), Photo(favorite = true))

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(
    name: String, photos: List<Photo> = mixed, surface: Surface = Surface.Photos(), online: Boolean = true, size: DpSize = phone, dark: Boolean = false,
    fontScale: Float = 1f, language: String = "en", before: () -> Unit = {},
  ) {
    // Sheets and questions are windows of their own, of the size of the screen.
    RuntimeEnvironment.setQualifiers("w${size.width.value.toInt()}dp-h${size.height.value.toInt()}dp-mdpi")
    RuntimeEnvironment.setFontScale(fontScale)
    val stage = Stage(scope, photos, surface, context(online = online))
    compose.setContent {
      DeviceConfigurationOverride(
        DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
          DeviceConfigurationOverride.Locales(LocaleList(language)) then
          DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
      ) {
        Themed(dark) {
          Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("window")) { SelectionActionsLayer(stage.actions, 96.dp) }
        }
      }
    }
    compose.waitForIdle()
    before()
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    captureScreenRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun tap(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performClick()

  @Test fun bar() = picture("bar")

  @Test fun barDark() = picture("bar-dark", dark = true)

  @Test fun barRightToLeft() = picture("bar-rtl", language = "ar")

  @Test fun barLargestFont() = picture("bar-font-200", fontScale = 2f, language = "de")

  @Test fun barLying() = picture("bar-lying", size = lying)

  @Test fun barOnTablet() = picture("bar-tablet", size = tablet)

  @Test fun barOffline() = picture("bar-offline", online = false, dark = true)

  @Test fun trash() = picture("trash", List(3) { Photo(trashed = true) }, Surface.Trash)

  @Test fun sheet() = picture("sheet") { tap("action:more") }

  @Test fun sheetLargestFont() = picture("sheet-font-200", fontScale = 2f, language = "fr") { tap("action:more") }

  @Test fun sheetOffline() = picture("sheet-offline", online = false) { tap("action:more") }

  @Test fun trashQuestion() = picture("question-trash") { tap("action:${AssetAction.Delete}") }

  @Test fun deleteForeverQuestion() = picture("question-delete-forever", List(2) { Photo(trashed = true, device = true) }, Surface.Trash, language = "ru") {
    tap("action:${AssetAction.Delete}")
  }

  @Test fun archived() = picture("said-archived", dark = true) {
    tap("action:more")
    tap("sheet:${AssetAction.Archive}")
  }
}
