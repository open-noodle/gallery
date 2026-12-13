package de.opennoodle.gallery.feature.settings

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.model.BarOffers
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Settings › Preferences › Navigation bar. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h1600dp-mdpi")
class BarScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var settings by mutableStateOf(AppSettings())
  private var offers by mutableStateOf(BarOffers(spaces = true, cleanup = true, trash = true))
  private var wide by mutableStateOf(false)
  private lateinit var view: View

  private fun show() {
    compose.setContent {
      view = LocalView.current
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalHaptics provides Haptics(view)) {
          GalleryTheme { BarScreen(settings, offers, wide, { settings = it(settings) }, {}) }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

  private fun tap(tag: String) {
    compose.onNodeWithTag(tag).performScrollTo().performClick()
    compose.waitForIdle()
  }

  private fun assertGone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  private fun preview(): List<String> =
    compose.onAllNodesWithTag("bar-preview", useUnmergedTree = true).fetchSemanticsNodes().single().children.map { it.config[SemanticsProperties.TestTag] }

  private fun actions(tag: String) = node(tag).fetchSemanticsNode().config[SemanticsActions.CustomActions]

  // Given a bar never arranged, when the page opens, then it shows the bar as it came: the Library, Albums, Spaces, Collections,
  // Search, and it is full.
  @Test
  fun `the page starts from the bar as it is, fixed places locked`() {
    show()
    assertEquals(listOf("bar-item:Photos", "bar-item:Albums", "bar-item:Spaces", "bar-item:Library", "bar-item:Search"), preview())
    node("bar-row:Photos:lock").assertIsDisplayed()
    node("bar-row:Search:lock").assertIsDisplayed()
    assertGone("bar-drag:Photos")
    assertGone("bar-remove:Photos")
    assertNull("nothing is saved by looking", settings.bar)
    tap("bar-add:People")
    assertEquals("full: a place goes before another comes", Haptic.Reject.constant(), shadowOf(view).lastHapticFeedbackPerformed())
    assertNull(settings.bar)
  }

  // Given the page, when a place is removed and one added, then each change is saved at once, and the preview follows.
  @Test
  fun `removing and adding is saved at once`() {
    show()
    tap("bar-remove:Spaces")
    assertEquals(listOf("Albums", "Library"), settings.bar)
    tap("bar-add:People")
    assertEquals(listOf("Albums", "Library", "People"), settings.bar)
    assertEquals(Haptic.Tick.constant(), shadowOf(view).lastHapticFeedbackPerformed())
    tap("bar-remove:Albums")
    assertEquals(listOf("Library", "People"), settings.bar)
    assertEquals(listOf("bar-item:Photos", "bar-item:Library", "bar-item:People", "bar-item:Search"), preview())
    assertNull("a phone's bar only", settings.barWide)
  }

  // Given a full bar, when another place is added, then it is refused: the footer turns red and the phone says no.
  @Test
  fun `a full bar refuses, and the footer says why in red`() {
    settings = AppSettings(bar = listOf("Albums", "Spaces", "Library"))
    show()
    node("bar-full").assertTextEquals("The navigation bar has room for up to 5 pages, Search included.")
    assertFalse("not refused before", SemanticsProperties.Error in node("bar-full").fetchSemanticsNode().config)
    tap("bar-add:Map")
    assertEquals(listOf("Albums", "Spaces", "Library"), settings.bar)
    assertEquals(Haptic.Reject.constant(), shadowOf(view).lastHapticFeedbackPerformed())
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
    assertTrue("refused", SemanticsProperties.Error in node("bar-full").fetchSemanticsNode().config)
    tap("bar-remove:Albums")
    assertFalse("room again", SemanticsProperties.Error in node("bar-full").fetchSemanticsNode().config)
    tap("bar-add:Map")
    assertEquals(listOf("Spaces", "Library", "Map"), settings.bar)
  }

  // Given the page, when a handle is dragged down by more than a row, then the place moves along the bar.
  @Test
  fun `a place is dragged along the bar by its handle`() {
    settings = AppSettings(bar = listOf("Albums", "People", "Map"))
    show()
    compose.onNodeWithTag("bar-drag:Albums", useUnmergedTree = true).performTouchInput {
      down(center)
      moveBy(Offset(0f, viewConfiguration.touchSlop + 1))
      moveBy(Offset(0f, 120f))
      up()
    }
    compose.waitForIdle()
    assertEquals(listOf("People", "Map", "Albums"), settings.bar)
  }

  // Given TalkBack, when a place's actions are used, then it moves earlier, later, or out of the bar.
  @Test
  fun `TalkBack moves and removes by actions`() {
    settings = AppSettings(bar = listOf("Albums", "People", "Map"))
    show()
    assertEquals(listOf("Move later", "Remove"), actions("bar-row:Albums").map { it.label })
    assertEquals(listOf("Move earlier", "Move later", "Remove"), actions("bar-row:People").map { it.label })
    compose.runOnIdle { actions("bar-row:People").first { it.label == "Move earlier" }.action() }
    assertEquals(listOf("People", "Albums", "Map"), settings.bar)
    compose.runOnIdle { actions("bar-item:Map").first { it.label == "Remove" }.action() }
    assertEquals(listOf("People", "Albums"), settings.bar)
    assertEquals(listOf("Move earlier", "Move later", "Remove"), actions("bar-item:People").map { it.label })
  }

  // Given a place the server lacks, when the page shows, then it is neither in the bar nor offered, and stays saved.
  @Test
  fun `a place the server lacks is kept, not shown`() {
    settings = AppSettings(bar = listOf("Cleanup", "People"))
    offers = BarOffers(spaces = false, cleanup = false, trash = true)
    show()
    assertGone("bar-row:Cleanup")
    assertGone("bar-add:Cleanup")
    assertGone("bar-add:Spaces")
    tap("bar-add:Map")
    assertEquals(listOf("People", "Map", "Cleanup"), settings.bar)
  }

  // Given a wide window, when the page changes the bar, then it changes the wide bar only.
  @Test
  fun `a wide window's bar is arranged apart`() {
    wide = true
    show()
    assertEquals(listOf("bar-item:Photos", "bar-item:Albums", "bar-item:Spaces", "bar-item:Library", "bar-item:Search"), preview())
    tap("bar-remove:Albums")
    assertEquals(listOf("Spaces", "Library"), settings.barWide)
    assertNull(settings.bar)
  }


}
