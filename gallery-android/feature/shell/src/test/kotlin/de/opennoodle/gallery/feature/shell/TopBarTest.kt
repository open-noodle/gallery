package de.opennoodle.gallery.feature.shell

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getAlignmentLinePosition
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.shell.TabTap
import de.opennoodle.gallery.ui.design.shell.TabTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * The top of every tab's first page (spec 2026-12-04, sections 1, 2 and 3).
 *
 * - Given any tab, when its first page shows, then the Gallery mark and the tab's name stand at the start of the header.
 * - Given two tabs, when one goes to the other, then the mark, the name's baseline, the icons and the picture stay on their pixels.
 * - Given Library or Collections, then the account's picture is there; given Spaces, its own button stands there instead.
 * - Given another tab, when the mark is tapped, then Library shows; given Library, then Library is tapped again.
 * - Given the Library's dates, when its page says the mark stands, then the mark swirls in, and back when it no longer does.
 * - Given photos under the header, then the status bar's icons are light, and as before once they are not.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1400dp-h1400dp-mdpi")
class TopBarTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val stage = ShellStage()

  private fun show(size: DpSize = Phone, fontScale: Float = 1f, reduced: Boolean = false) {
    compose.setContent { Window(size, fontScale = fontScale, reduced = reduced) { stage.Show() } }
    compose.waitForIdle()
  }

  private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

  private fun baseline(tag: String): Dp = bounds(tag).top + compose.onNodeWithTag(tag, useUnmergedTree = true).getAlignmentLinePosition(FirstBaseline)

  private fun host(tab: Tab) = compose.runOnIdle { stage.hosts.getValue(tab) }

  private fun go(tab: Tab) {
    compose.onNodeWithTag("tab:$tab").performClick()
    compose.waitForIdle()
  }

  private fun assertGone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  private fun near(expected: Dp, actual: Dp, what: String) = assertTrue("$what: $expected, was $actual", abs(expected.value - actual.value) < .5f)

  private fun pass(ms: Int) = repeat(ms / 16) {
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  @Test
  fun `every tab's first page has the mark and its name`() {
    show()
    for ((tab, name) in listOf(Tab.Photos to "Library", Tab.Spaces to "Spaces", Tab.Library to "Collections")) {
      go(tab)
      compose.onNodeWithTag("home-mark").assertIsDisplayed()
      compose.onNodeWithTag("title").assertContentDescriptionEquals(name).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
      near(32.dp, bounds("home-mark-picture").width, "$tab: the mark's side")
      near(48.dp, bounds("home-mark").width, "$tab: the mark's touch")
      // 18 dp in from the side, 4 more for the mark: where iOS has it.
      near(22.dp, bounds("home-mark-picture").left, "$tab: the mark's start")
      near(bounds("home-mark-picture").right + 10.dp, bounds("title-name").left, "$tab: the name beside it")
    }
  }

  @Test
  fun `nothing in the header moves from tab to tab`() {
    show()
    fun place() = listOf(bounds("home-mark-picture"), baseline("title-name"))
    val photos = place()
    val picture = bounds("account")
    go(Tab.Library)
    assertEquals("the mark and the name's baseline on Collections", photos, place())
    assertEquals("the picture on Collections", picture, bounds("account"))
    go(Tab.Spaces)
    assertEquals("the mark and the name's baseline on Spaces", photos, place())
    assertGone("account")
    val button = bounds("action:Spaces")
    near(picture.right, button.right, "Spaces' button where the picture is")
    near((picture.top + picture.bottom) / 2, (button.top + button.bottom) / 2, "and on its line")
    go(Tab.Photos)
    assertEquals(photos, place())
    assertEquals(picture, bounds("account"))
  }

  @Test
  fun `nothing moves at a larger font either`() {
    show(fontScale = 1.6f)
    val photos = listOf(bounds("home-mark-picture"), baseline("title-name"), bounds("account"))
    go(Tab.Library)
    assertEquals(photos, listOf(bounds("home-mark-picture"), baseline("title-name"), bounds("account")))
  }

  @Test
  fun `the picture is on Library and Collections only`() {
    stage.spacesInDock = false
    show(Tablet)
    for (tab in Standard) {
      go(tab)
      if (tab == Tab.Photos || tab == Tab.Library) compose.onNodeWithTag("account").assertIsDisplayed() else assertGone("account")
    }
  }

  @Test
  fun `the mark leads to Library, and on Library it is Library tapped again`() {
    show()
    go(Tab.Spaces)
    compose.runOnIdle { stage.taps.clear() }
    compose.onNodeWithTag("home-mark").assertContentDescriptionEquals("Library").performClick()
    compose.waitForIdle()
    assertEquals(Tab.Photos, stage.navigation.tab)
    assertEquals(listOf(Tab.Photos to TabTap(false)), stage.taps)
    compose.runOnIdle { stage.taps.clear() }
    compose.onNodeWithTag("home-mark").performClick()
    compose.waitForIdle()
    assertEquals(listOf(Tab.Photos to TabTap(true)), stage.taps)
  }

  @Test
  fun `the Library's dates take the mark's place, swirling, and give it back`() {
    show()
    val photos = host(Tab.Photos)
    compose.runOnIdle {
      photos.title = TabTitle("3 March", "2025")
      photos.markStands = true
    }
    compose.onNodeWithTag("title").assertContentDescriptionEquals("Library")
    compose.mainClock.autoAdvance = false
    compose.runOnIdle { photos.markStands = false }
    pass(320)
    compose.onNodeWithTag("home-mark").assertExists()
    pass(900)
    assertGone("home-mark")
    compose.onNodeWithTag("title").assertContentDescriptionEquals("3 March, 2025")
    // Back at the top it plays the other way, and turned round halfway it goes back from where it stands.
    compose.runOnIdle { photos.markStands = true }
    pass(240)
    compose.onNodeWithTag("home-mark").assertExists()
    compose.runOnIdle { photos.markStands = false }
    pass(900)
    assertGone("home-mark")
  }

  @Test
  fun `back at the top the mark shows at once and stands within 600 ms`() {
    show()
    val photos = host(Tab.Photos)
    compose.runOnIdle {
      photos.title = TabTitle("3 March", "2025")
      photos.markStands = false
    }
    compose.waitForIdle()
    assertGone("home-mark")
    compose.mainClock.autoAdvance = false
    compose.runOnIdle { photos.markStands = true }
    // Before, nothing showed for about half a second.
    pass(200)
    compose.onNodeWithTag("home-mark").assertExists()
    pass(440)
    compose.onNodeWithTag("title").assertContentDescriptionEquals("Library")
  }

  @Test
  fun `with less motion the change is a short fade`() {
    show(reduced = true)
    val photos = host(Tab.Photos)
    compose.runOnIdle { photos.title = TabTitle("3 March", "2025") }
    compose.mainClock.autoAdvance = false
    compose.runOnIdle { photos.markStands = true }
    pass(240)
    compose.onNodeWithTag("home-mark").assertExists()
    compose.runOnIdle { photos.markStands = false }
    pass(240)
    assertGone("home-mark")
  }

  @Test
  fun `a page that opens with its dates shows them at once`() {
    stage.photosTitle = TabTitle("3 March", "2025")
    show()
    assertGone("home-mark")
    compose.onNodeWithTag("title").assertContentDescriptionEquals("3 March, 2025")
  }

  @Test
  fun `under photos the status bar's icons are light, and as they were after`() {
    show()
    val bars = compose.runOnIdle { WindowCompat.getInsetsController((compose.activity as Activity).window, compose.activity.window.decorView) }
    compose.runOnIdle { bars.isAppearanceLightStatusBars = true }
    compose.runOnIdle { host(Tab.Photos).overPhotos = true }
    compose.waitForIdle()
    assertFalse(compose.runOnIdle { bars.isAppearanceLightStatusBars })
    // Another tab has no photos under its header.
    go(Tab.Library)
    assertTrue(compose.runOnIdle { bars.isAppearanceLightStatusBars })
    go(Tab.Photos)
    assertFalse(compose.runOnIdle { bars.isAppearanceLightStatusBars })
    compose.runOnIdle { host(Tab.Photos).overPhotos = false }
    compose.waitForIdle()
    assertTrue(compose.runOnIdle { bars.isAppearanceLightStatusBars })
  }

  /**
   * Given an album on its dark cover (light icons), when a light page opens above it, then the icons are dark, and light again once it
   * went (owner, 2026-12-06: Spaces, Family, Options, People kept the space's white icons on its light page). The album page stays
   * composed beneath the page above it.
   */
  @Test
  fun `a light page above a page on its cover has dark status icons, and the cover's come back when it goes`() {
    show()
    val bars = compose.runOnIdle { WindowCompat.getInsetsController((compose.activity as Activity).window, compose.activity.window.decorView) }
    compose.runOnIdle { de.opennoodle.gallery.ui.design.shell.SystemBarLooks.of(compose.activity.window).theme(dark = false) }
    stage.albumOnCover = true
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1)))
    compose.waitForIdle()
    assertFalse("on the cover", compose.runOnIdle { bars.isAppearanceLightStatusBars })
    stage.navigation = stage.navigation.push(Route.Settings)
    compose.waitForIdle()
    assertTrue("the light page on top", compose.runOnIdle { bars.isAppearanceLightStatusBars })
    stage.navigation = stage.navigation.leave(stage.navigation.pages.last().id)
    compose.waitForIdle()
    assertFalse("back on the cover", compose.runOnIdle { bars.isAppearanceLightStatusBars })
    stage.navigation = stage.navigation.leave(stage.navigation.pages.last().id)
    compose.waitForIdle()
    assertTrue("the tab, light", compose.runOnIdle { bars.isAppearanceLightStatusBars })
  }

  /** Given backup's state, the picture's sign: done a check, attention and failing alike, view-only an eye over it all. */
  @Test
  fun `the picture's sign follows backup, and view-only mode over it`() {
    show()
    for ((badge, sign) in listOf(
      BackupBadge.Off to "Off", BackupBadge.Waiting to "Waiting", BackupBadge.Attention to "attention", BackupBadge.Failing to "attention",
      BackupBadge.Done to "Done",
    )) {
      compose.runOnIdle { stage.backup = BackupSlot(badge, "") { } }
      compose.onNodeWithTag("account-sign:$sign", useUnmergedTree = true).assertExists()
    }
    compose.runOnIdle { stage.backup = BackupSlot(BackupBadge.Working(.5f), "") { } }
    compose.waitForIdle()
    for (sign in listOf("Off", "Waiting", "attention", "Done")) assertGone("account-sign:$sign")
    compose.runOnIdle { stage.readOnly = true }
    compose.onNodeWithTag("account-sign:read-only", useUnmergedTree = true).assertExists()
  }

  @Test
  fun `the sync line lies where the Library's photos begin, and at the top elsewhere`() {
    stage.syncing = true
    show()
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
    val room = host(Tab.Photos).room.top
    near(room - 3.dp, bounds("sync-line").top, "on Library")
    go(Tab.Library)
    near(0.dp, bounds("sync-line").top, "on Collections")
  }
}
