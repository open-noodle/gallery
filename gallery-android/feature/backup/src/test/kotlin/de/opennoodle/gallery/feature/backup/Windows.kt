package de.opennoodle.gallery.feature.backup

import android.view.View
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.robolectric.Shadows.shadowOf

/** How somebody may have set up a window. */
enum class Setup(val size: DpSize, val dark: Boolean = false, val fontScale: Float = 1f, val language: String = "en") {
  Phone(DpSize(412.dp, 915.dp)),
  Dark(DpSize(412.dp, 915.dp), dark = true),
  RightToLeft(DpSize(412.dp, 915.dp), language = "ar"),
  Font200(DpSize(412.dp, 915.dp), fontScale = 2f, language = "de"),
  Lying(DpSize(915.dp, 412.dp)),
  Tablet(DpSize(1280.dp, 800.dp)),
}

@Composable
fun Window(setup: Setup = Setup.Phone, reduced: Boolean = false, onView: (View) -> Unit = {}, content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(setup.size) then DeviceConfigurationOverride.FontScale(setup.fontScale) then DeviceConfigurationOverride.DarkMode(setup.dark) then
      DeviceConfigurationOverride.Locales(LocaleList(setup.language)) then
      DeviceConfigurationOverride.LayoutDirection(if (setup.language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    val view = LocalView.current
    onView(view)
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(
        LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full, LocalHaptics provides Haptics(view), LocalDevicePictures provides PlainPictures,
      ) { GalleryTheme(ThemeSettings(preset = ColorPreset.Indigo)) { Box(Modifier.testTag("window")) { content() } } }
    }
  }
}

val View.lastHaptic: Int get() = shadowOf(this).lastHapticFeedbackPerformed()
