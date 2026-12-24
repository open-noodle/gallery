package de.opennoodle.gallery.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Settings › Asset Viewer: View Full HDR. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h1600dp-mdpi")
class ViewerSettingsScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var settings by mutableStateOf(ViewerSettings())

  private fun show(showsHdr: Boolean) {
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalHaptics provides Haptics(null)) {
          GalleryTheme { ViewerSettingsScreen(settings, hasDataSaver = false, showsHdr = showsHdr, onChange = { settings = it(settings) }, onBack = {}) }
        }
      }
    }
    compose.waitForIdle()
  }

  @Test
  fun `full HDR is off until it is chosen, and changes nothing else`() {
    show(showsHdr = true)
    assertEquals(false, settings.hdr)
    compose.onNodeWithTag("view-hdr").performScrollTo().performClick()
    compose.waitForIdle()
    assertEquals(ViewerSettings(hdr = true), settings)
  }

  @Test
  fun `a phone that cannot show it does not list it`() {
    show(showsHdr = false)
    compose.onAllNodesWithTag("view-hdr").assertCountEquals(0)
    compose.onAllNodesWithTag("load-original").assertCountEquals(1)
  }
}
