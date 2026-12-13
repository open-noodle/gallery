package de.opennoodle.gallery.feature.locked

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h2000dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  private val phone = DpSize(412.dp, 915.dp)
  private val lying = DpSize(915.dp, 412.dp)
  private val tablet = DpSize(1280.dp, 800.dp)
  private val scope = CoroutineScope(Dispatchers.Unconfined)

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(
    name: String, locked: FakeLocked = FakeLocked(scope, biometrics = FakeBiometrics(BiometricsState.Off)), size: DpSize = phone, dark: Boolean = false, fontScale: Float = 1f,
    language: String = "en", before: () -> Unit = {},
  ) {
    compose.setContent {
      DeviceConfigurationOverride(
        DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
          DeviceConfigurationOverride.Locales(LocaleList(language)) then
          DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
      ) { Stage(dark) { Box(Modifier.testTag("window")) { Screen(locked) } } }
    }
    compose.waitForIdle()
    before()
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Composable
  private fun Screen(locked: FakeLocked) = LockedScreen(locked.model, PlainLockedGrid(PaintedPictures, {}), {})

  private fun keys(pin: String) = pin.forEach { compose.onNodeWithTag("key:$it").performClick() }

  @Test fun pin() = picture("pin") { keys("123") }

  @Test fun pinDark() = picture("pin-dark", dark = true) { keys("000000") }

  @Test fun pinRightToLeft() = picture("pin-rtl", language = "ar") { keys("12") }

  @Test fun pinLargestFont() = picture("pin-font-200", fontScale = 2f, language = "de")

  @Test fun pinLying() = picture("pin-lying", size = lying) { keys("1234") }

  @Test fun pinLyingLargestFont() = picture("pin-lying-font-200", size = lying, fontScale = 2f, language = "fr")

  @Test fun pinOnTablet() = picture("pin-tablet", size = tablet)

  @Test fun pinWithoutPassword() = picture("pin-no-password", FakeLocked(scope, FakeFolder(password = false)))

  @Test fun setup() = picture("setup", FakeLocked(scope, FakeFolder(pin = null)))

  @Test fun setupSmall() = picture("setup-small", FakeLocked(scope, FakeFolder(pin = null)), size = DpSize(320.dp, 560.dp))

  @Test fun reset() = picture("reset") { compose.onNodeWithTag("forgot").performClick() }

  @Test fun offline() = picture("offline", FakeLocked(scope, online = MutableStateFlow(false)), dark = true)

  @Test fun tooOld() = picture("too-old", FakeLocked(scope, FakeFolder().apply { error = AppError.Unsupported }))

  @Test fun folder() = picture("folder", FakeLocked(scope, photos = 23)) { keys("123456") }

  @Test fun folderDark() = picture("folder-dark", FakeLocked(scope, photos = 23), dark = true) { keys("123456") }

  @Test fun folderOnTablet() = picture("folder-tablet", FakeLocked(scope, photos = 23), size = tablet) { keys("123456") }

  @Test fun folderEmpty() = picture("folder-empty", FakeLocked(scope, photos = 0)) { keys("123456") }

  private fun select() {
    keys("123456")
    compose.onAllNodesWithTag("tile")[1].performClick()
    compose.onAllNodesWithTag("tile")[2].performClick()
  }

  @Test fun selecting() = picture("selecting", FakeLocked(scope, photos = 23), before = ::select)

  @Test fun selectingRightToLeft() = picture("selecting-rtl", FakeLocked(scope, photos = 23), language = "ar", before = ::select)

  @Test fun selectingLargestFont() = picture("selecting-font-200", FakeLocked(scope, photos = 23), fontScale = 2f, language = "de", before = ::select)
}
