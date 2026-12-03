package de.opennoodle.gallery.feature.incoming

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp-mdpi")
class IncomingPageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val chosen = mutableListOf<Target?>()
  private val actions = object : IncomingActions {
    override fun upload() = Unit
    override fun retry() = Unit
    override fun choose(target: Target?) {
      chosen += target
    }
    override fun leave() = Unit
  }
  private val album = Target(Target.Kind.Album, "a1", "Holidays")
  private val space = Target(Target.Kind.Space, "s1", "Family")

  @Test
  fun `where they go is chosen from a sheet, spaces first`() {
    val batch = Batch("b", Purpose.Upload, 0, listOf(IncomingFile(0, "a.jpg", "image/jpeg", 1)), ready = true)
    val state = IncomingState(batch, listOf(IncomingRow(batch.files[0], null)), online = true, mayUpload = true)
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme { IncomingPage(state, listOf(album, space), { null }, actions) }
        }
      }
    }
    compose.onNodeWithTag("choose-target").performClick()
    compose.onAllNodesWithTag("choice:target-s1").assertCountEquals(1)
    compose.onNodeWithTag("choice:target-a1").performClick()
    assertEquals(listOf<Target?>(album), chosen)
    compose.onAllNodesWithTag("choice:target-a1").assertCountEquals(0)
  }
}
