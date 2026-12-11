package de.opennoodle.gallery.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RowCountTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun `a row's count is written in the app's language, not the phone's`() {
    val german = StringsLoader(ApplicationProvider.getApplicationContext()).load(AppLocale("de"))
    compose.setContent {
      Window(language = "en") {
        CompositionLocalProvider(LocalStrings provides german) { Text(count(1200), Modifier.testTag("count")) }
      }
    }
    compose.onNodeWithTag("count").assertTextEquals("1.200")
  }
}
