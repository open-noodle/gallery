package de.opennoodle.gallery.feature.shell

import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.SearchStopAt
import de.opennoodle.gallery.core.model.RemoteId
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.TabTap
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.motion.Haptic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.math.abs

/** `gallery_bottom_nav_test.dart`, `gallery_tab_shell_test.dart`, `gallery_dock_test.dart`, `immich_sliver_app_bar_logo_test.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1400dp-h1400dp-mdpi")
class ShellTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val stage = ShellStage()
  private lateinit var view: View

  private fun show(size: DpSize = Phone, fontScale: Float = 1f, language: String = "en") {
    compose.setContent { Window(size, fontScale = fontScale, language = language, onView = { view = it }) { stage.Show() } }
    compose.waitForIdle()
  }

  private fun tab(tab: Any) = compose.onNodeWithTag("tab:$tab")

  private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

  /** As it is seen, scaled and all. */
  private fun seen(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

  private fun assertGone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  private fun drag(tab: Tab, by: Float) =
    compose.onNodeWithTag("list:$tab").performTouchInput { swipe(center, center + Offset(0f, by), 400) }

  private fun back() {
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  private fun canGoBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.hasEnabledCallbacks() }

  private fun assertNear(expected: Float, actual: androidx.compose.ui.unit.Dp) = assertTrue("$expected $actual", abs(expected - actual.value) < 1.5f)

  /** Frame by frame, with the clock stopped: what is written in one is seen in the next. */
  private fun pass(ms: Int) = repeat(ms / 16) {
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  // Places

  @Test
  fun `while casting the bar says to which screen, and leads to it, and not otherwise (cast_action_test)`() {
    show()
    compose.onNodeWithTag("header-cast").assertDoesNotExist()
    compose.runOnIdle { stage.castingTo = "Living room" }
    compose.onNodeWithTag("header-cast").assertIsDisplayed().assertContentDescriptionEquals("Casting to Living room").performClick()
    assertEquals(1, stage.casts)
    compose.runOnIdle { stage.castingTo = null }
    compose.onNodeWithTag("header-cast").assertDoesNotExist()
  }

  @Test
  fun `a phone has four places, and search once there is one`() {
    show()
    for (tab in Standard) tab(tab).assertIsDisplayed().assertHasClickAction()
    tab(Tab.Photos).assertIsSelected().assertContentDescriptionEquals("Library")
    assertGone("tab:Search")
    stage.hasSearch = true
    tab("Search").assertIsDisplayed().assertIsNotSelected()
  }

  @Test
  fun `the bar takes the width between its sides, and the grouping row lies above it`() {
    show()
    val bar = bounds("dock-tabs")
    assertNear(20f, bar.left)
    assertNear(412f - 20, bar.right)
    assertNear(64f, bar.height)
    assertNear(915f - 26, bar.bottom)
    val row = bounds("dock-row")
    assertNear(bar.top.value - 10, row.bottom)
    assertNear(46f, row.height)
    assertNear(372f, row.width)
  }

  @Test
  fun `a phone has Albums and Spaces side by side, and the server decides about Spaces`() {
    show()
    tab(Tab.Albums).assertIsDisplayed()
    tab(Tab.Spaces).assertIsDisplayed()
    assertTrue(bounds("tab:Albums").left < bounds("tab:Spaces").left)
    stage.capabilities = Stock
    tab(Tab.Albums).assertIsDisplayed()
    assertGone("tab:Spaces")
  }

  @Test
  fun `swapping Spaces and Albums keeps the place, on it and off it`() {
    stage.bar = SpacesOnly
    show()
    tab(Tab.Spaces).performClick()
    compose.onNodeWithTag("list:Spaces").assertIsDisplayed()
    stage.bar = AlbumsOnly
    compose.onNodeWithTag("list:Albums").assertIsDisplayed()
    compose.onNodeWithTag("list:Spaces").assertIsNotDisplayed()
    tab(Tab.Albums).assertIsSelected()
    stage.bar = SpacesOnly
    compose.onNodeWithTag("list:Spaces").assertIsDisplayed()
    tab(Tab.Library).performClick()
    stage.bar = AlbumsOnly
    compose.onNodeWithTag("list:Library").assertIsDisplayed()
  }

  @Test
  fun `a swap while a page covers the shell is there when it goes`() {
    stage.bar = SpacesOnly
    show()
    tab(Tab.Spaces).performClick()
    stage.navigation = stage.navigation.push(Route.Settings)
    compose.waitForIdle()
    stage.bar = AlbumsOnly
    back()
    compose.onNodeWithTag("list:Albums").assertIsDisplayed()
  }

  // An album or a space keeps the dock, as iOS keeps its tab bar

  private fun inPageDock(tag: String) = compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("page-dock")))

  @Test
  fun `an album keeps the dock, with its own Years, Months and All in it, and leaves room for it`() {
    // Given an album opened from Albums.
    stage.bar = Standard
    show()
    tab(Tab.Albums).performClick()
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1)))
    compose.waitForIdle()
    // Then the dock is there, its tab still Albums, with the album's Years, Months and All.
    compose.onNodeWithTag("page-dock").assertIsDisplayed()
    inPageDock("tab:Albums").assertIsSelected()
    inPageDock("grouping:Months").performClick()
    assertEquals(Grouping.Months, stage.albumGrouping.current)
    assertEquals(Grouping.All, stage.grouping!!.current)
    // And the album knows how much of its bottom the dock covers.
    val dock = compose.onNodeWithTag("page-dock").getBoundsInRoot()
    assertNear((compose.onRoot().getBoundsInRoot().bottom - dock.top).value + 24f, stage.albumRoom!!)
  }

  @Test
  fun `a tab of an album's dock closes it and shows that tab`() {
    stage.bar = Standard
    show()
    tab(Tab.Albums).performClick()
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1))).push(Route.Album(RemoteId(1, 2)))
    compose.waitForIdle()
    inPageDock("tab:Library").performClick()
    compose.waitForIdle()
    assertEquals(emptyList<Any>(), stage.navigation.pages)
    assertEquals(Tab.Library, stage.navigation.tab)
    compose.onNodeWithTag("list:Library").assertIsDisplayed()
    assertGone("page-dock")
  }

  @Test
  fun `while an album's photos are chosen its dock gives way to their bar`() {
    show()
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1)))
    compose.waitForIdle()
    compose.runOnIdle { stage.albumSelecting = true }
    compose.waitForIdle()
    assertGone("page-dock")
  }

  @Test
  fun `a page that does not ask for it has no dock, and a phone lying down keeps the album's own row`() {
    show()
    stage.navigation = stage.navigation.push(Route.Settings)
    compose.waitForIdle()
    assertGone("page-dock")
    compose.runOnIdle { stage.navigation = Navigation().push(Route.Album(RemoteId(1, 1))) }
    compose.waitForIdle()
    compose.onNodeWithTag("page-dock").assertIsDisplayed()
  }

  @Test
  fun `lying down, an album has no dock`() {
    show(PhoneLying)
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1)))
    compose.waitForIdle()
    assertGone("page-dock")
    assertEquals(0.dp, stage.albumRoom)
  }

  @Test
  fun `what a search found opens with the keyboard put away`() {
    // Given a search typed into on Albums.
    stage.bar = Standard
    show()
    tab(Tab.Albums).performClick()
    compose.onNodeWithTag("field:Albums").performClick()
    compose.onNodeWithTag("field:Albums").assertIsFocused()
    // When what it found is opened, the field lets go: the keyboard goes with it.
    compose.onNodeWithTag("open:Albums").performClick()
    compose.waitForIdle()
    assertEquals(Route.Album(RemoteId(1, 1)), stage.navigation.pages.last().route)
    compose.onNodeWithTag("field:Albums").assertIsNotFocused()
  }

  // Taps

  @Test
  fun `a tap shows the tab, ticks, and tells its page`() {
    show()
    tab(Tab.Library).performClick()
    compose.onNodeWithTag("list:Library").assertIsDisplayed()
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
    tab(Tab.Library).assertIsSelected()
    tab(Tab.Photos).assertIsNotSelected()
    assertEquals(Haptic.Tick.constant(), view.lastHaptic)
    compose.onNodeWithTag("title").assertContentDescriptionEquals("Collections")
    compose.runOnIdle {
      assertTrue(stage.hosts.getValue(Tab.Library).isShown)
      assertFalse(stage.hosts.getValue(Tab.Photos).isShown)
    }
  }

  @Test
  fun `the tab tapped again scrolls to the top, and every tap refreshes`() {
    show()
    tab(Tab.Photos).performClick()
    tab(Tab.Spaces).performClick()
    compose.waitForIdle()
    tab(Tab.Photos).performClick()
    tab(Tab.Spaces).performClick()
    tab(Tab.Spaces).performClick()
    compose.waitForIdle()
    assertEquals(
      "a page asks by itself when it comes",
      listOf(Tab.Photos to TabTap(true), Tab.Photos to TabTap(false), Tab.Spaces to TabTap(false), Tab.Spaces to TabTap(true)), stage.taps,
    )
  }

  @Test
  fun `a server that has not said it has spaces is not asked for them`() {
    stage.capabilities = Capabilities.Unknown
    show()
    repeat(3) { tab(Tab.Spaces).performClick() }
    tab(Tab.Library).performClick()
    tab(Tab.Library).performClick()
    compose.waitForIdle()
    assertTrue(stage.taps.none { it.first == Tab.Spaces })
    assertEquals(Tab.Library to TabTap(true), stage.taps.last())
  }

  @Test
  fun `the other tabs are composed ahead once the start has settled, unseen, one at a time`() {
    compose.mainClock.autoAdvance = false
    show()
    assertEquals(setOf(Tab.Photos), stage.composed)
    compose.mainClock.advanceTimeBy(1_500)
    assertEquals("not while the start settles", setOf(Tab.Photos), stage.composed)
    compose.mainClock.advanceTimeBy(700)
    assertEquals("one first", 2, stage.composed.size)
    compose.mainClock.advanceTimeBy(2_000)
    assertEquals("those of the bar, and no other", Standard.toSet(), stage.composed)
    compose.onNodeWithText("Library 0").assertIsNotDisplayed()
    compose.mainClock.autoAdvance = true
  }

  @Test
  fun `a tab composed ahead leaves the dock folded as the shown page has it`() {
    show()
    drag(Tab.Photos, -200f)
    assertNear(56f, bounds("dock-tabs").width)
    compose.mainClock.advanceTimeBy(4_000)
    compose.waitForIdle()
    assertEquals(Standard.toSet(), stage.composed)
    assertNear(56f, bounds("dock-tabs").width)
  }

  @Test
  fun `tabs are composed when first shown, and kept`() {
    compose.mainClock.autoAdvance = false
    show()
    assertEquals(setOf(Tab.Photos), stage.composed)
    compose.mainClock.autoAdvance = true
    tab(Tab.Library).performClick()
    compose.waitForIdle()
    drag(Tab.Library, -300f)
    compose.onNodeWithText("Library 0").assertIsNotDisplayed()
    compose.onNodeWithTag("tab:Library").performClick() // unfolds
    tab(Tab.Photos).performClick()
    tab(Tab.Library).performClick()
    compose.onNodeWithText("Library 0").assertIsNotDisplayed()
  }

  // Folding

  @Test
  fun `scrolling folds to a circle, the row and nothing else`() {
    show()
    drag(Tab.Photos, -200f)
    val circle = bounds("dock-tabs")
    assertNear(56f, circle.width)
    assertNear(56f, circle.height)
    assertNear(20f, circle.left)
    val row = bounds("dock-row")
    assertNear(20f + 56 + 10, row.left)
    assertNear(392f, row.right)
    assertGone("tab:Library")
    tab(Tab.Photos).assertIsSelected()
    val room = compose.runOnIdle { stage.hosts.getValue(Tab.Photos).room }
    drag(Tab.Photos, 100f)
    assertNear(372f, bounds("dock-tabs").width)
    assertEquals("the room under it never changes", room, compose.runOnIdle { stage.hosts.getValue(Tab.Photos).room })
  }

  @Test
  fun `search starts on the page shown, the dock leaves for its field, and the close ends it there`() {
    stage.hasSearch = true
    show()
    drag(Tab.Photos, -200f)
    assertNear(392f - 56, bounds("dock-search").left)
    tab("Search").performClick()
    assertEquals(SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}"), stage.navigation.search)
    compose.onNodeWithTag("search").assertIsDisplayed()
    assertGone("dock")
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    compose.onNodeWithTag("search-close").performClick()
    assertFalse(stage.navigation.searching)
    compose.onNodeWithTag("dock").assertIsDisplayed()
  }

  @Test
  fun `a list searches itself where it is, the dock leaves for its field, an item covers it, Back ends it before the tab`() {
    stage.hasSearch = true
    show()
    tab(Tab.Spaces).performClick()
    tab("Search").performClick()
    assertTrue(stage.navigation.listShown)
    assertEquals("no session, no other tab", Tab.Spaces to false, stage.navigation.tab to stage.navigation.searching)
    compose.onNodeWithTag("list-search").assertIsDisplayed()
    assertGone("dock")
    // An album opened from it covers it; Back brings the list and its field again.
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1)))
    compose.waitForIdle()
    assertGone("list-search")
    back()
    compose.onNodeWithTag("list-search").assertIsDisplayed()
    back()
    assertEquals("Back ends it first, on its tab", Tab.Spaces to null, stage.navigation.tab to stage.navigation.list)
    compose.onNodeWithTag("dock").assertIsDisplayed()
    assertGone("list-search")
    tab("Search").performClick()
    compose.onNodeWithTag("list-search-close").performClick()
    assertEquals(null, stage.navigation.list)
    compose.onNodeWithTag("dock").assertIsDisplayed()
  }

  @Test
  fun `on a tablet a list's search takes the bar away too, and its close gives it back`() {
    stage.hasSearch = true
    show(Tablet)
    tab(Tab.Albums).performClick()
    tab("Search").performClick()
    assertTrue(stage.navigation.listShown)
    // As on phones.
    assertGone("dock")
    compose.onNodeWithTag("list-search-close").performClick()
    assertEquals(null, stage.navigation.list)
    compose.onNodeWithTag("dock").assertIsDisplayed()
  }

  @Test
  fun `the count stands in the title, with the page's Years, Months and All`() {
    stage.hasSearch = true
    show()
    tab("Search").performClick()
    compose.onNodeWithTag("search-count").assertIsDisplayed()
    assertTrue("the tab's own row is handed to the count's menu", stage.countGrouping === stage.grouping)
    back()
    assertGone("search-count")
    assertGone("search")
  }

  @Test
  fun `a search on a page ends before the page, and a page pushed over it ends it`() {
    stage.hasSearch = true
    show()
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1)))
    compose.waitForIdle()
    stage.navigation = stage.navigation.search(SearchAt(Tab.Photos, 1, stage.navigation.topPage, "{}"), Policy())
    compose.waitForIdle()
    compose.onNodeWithTag("search").assertIsDisplayed()
    back()
    assertFalse(stage.navigation.searching)
    assertEquals("the page stays", 1, stage.navigation.pages.size)
    back()
    assertEquals(emptyList<Any>(), stage.navigation.pages)
  }

  @Test
  fun `on a page the search moved to, Back leaves the page rather than ending the search`() {
    stage.hasSearch = true
    show()
    stage.navigation = stage.navigation.push(Route.Album(RemoteId(1, 1)))
    compose.waitForIdle()
    val stop = SearchStopAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}")
    stage.navigation = stage.navigation.search(SearchAt(Tab.Photos, 1, stage.navigation.topPage, "{}", trail = listOf(stop)), Policy())
    compose.waitForIdle()
    back()
    assertEquals("the page leaves, and search walks the search back with it", emptyList<Any>(), stage.navigation.pages)
  }

  /**
   * Given a space person's Search, which searched the Library with the Spaces tab's pages kept as its way back, when
   * ✕ ends it, then the Spaces tab shows again with the person's page on top; and when Back ends it, the same, and Back then leaves the
   * person's page for the space's people.
   */
  @Test
  fun `a search a page of another tab started in the Library ends back on that page, by its close and by Back`() {
    stage.hasSearch = true
    show()
    val space = RemoteId(1, 7)
    val person = Navigation().select(Tab.Spaces, Policy()).push(Route.Space(space)).push(Route.SpacePeople(space)).push(Route.Person(RemoteId(1, 9), space))
    val stop = SearchStopAt(Tab.Spaces, 3, person.topPage, "{}", pages = person.pages)
    val library = person.copy(tab = Tab.Photos, pages = emptyList()).search(SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}", trail = listOf(stop)), Policy())

    stage.navigation = library
    compose.waitForIdle()
    compose.onNodeWithTag("search-close").performClick()
    compose.waitForIdle()
    assertEquals(person, stage.navigation)

    stage.navigation = library
    compose.waitForIdle()
    back()
    assertEquals(person, stage.navigation)
    back()
    assertEquals(listOf(Route.Space(space), Route.SpacePeople(space)), stage.navigation.pages.map { it.route })
  }

  @Test
  fun `the circle unfolds and never changes the tab`() {
    show()
    tab(Tab.Library).performClick()
    drag(Tab.Library, -200f)
    assertNear(56f, bounds("dock-tabs").width)
    tab(Tab.Library).performClick()
    assertNear(372f, bounds("dock-tabs").width)
    assertEquals(Tab.Library, stage.navigation.tab)
    assertTrue("nor counts as a tap on it", stage.taps.none { it.second.again })
  }

  @Test
  fun `another tab unfolds, and back on the first it is unfolded`() {
    show()
    drag(Tab.Photos, -200f)
    back()
    drag(Tab.Photos, 60f)
    tab(Tab.Library).performClick()
    assertNear(372f, bounds("dock-tabs").width)
    drag(Tab.Library, -200f)
    back()
    assertNear(372f, bounds("dock-tabs").width)
  }

  @Test
  fun `another page in the same place starts unfolded`() {
    stage.bar = SpacesOnly
    show()
    tab(Tab.Spaces).performClick()
    drag(Tab.Spaces, -200f)
    assertNear(56f, bounds("dock-tabs").width)
    stage.bar = AlbumsOnly
    compose.waitForIdle()
    assertNear(372f, bounds("dock-tabs").width)
  }

  @Test
  fun `a tab that was left scrolled starts unfolded, however it is come to`() {
    show()
    drag(Tab.Photos, -300f)
    tab(Tab.Photos).performClick()
    tab(Tab.Library).performClick()
    drag(Tab.Library, -300f)
    assertNear(56f, bounds("dock-tabs").width)
    stage.navigation = stage.navigation.readOnly()
    compose.waitForIdle()
    compose.onNodeWithText("Photos 0").assertIsNotDisplayed()
    assertNear(372f, bounds("dock-tabs").width)
  }

  @Test
  fun `a tab without grouping has only the bar, and less room under it`() {
    show()
    val photos = compose.runOnIdle { stage.hosts.getValue(Tab.Photos).room.bottom }
    tab(Tab.Library).performClick()
    compose.onNodeWithTag("dock-row", useUnmergedTree = true).assertIsNotDisplayed()
    val library = compose.runOnIdle { stage.hosts.getValue(Tab.Library).room.bottom }
    assertEquals(photos, library + 56.dp)
    assertEquals(26.dp + 64.dp + 24.dp, library)
  }

  @Test
  fun `selection and the keyboard hide the dock`() {
    show()
    stage.selecting = true
    compose.waitForIdle()
    assertGone("dock")
    stage.selecting = false
    compose.onNodeWithTag("dock").assertIsDisplayed()
    for ((height, shown) in listOf(79 to true, 81 to false, 0 to true)) {
      compose.runOnIdle {
        val insets = android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, height)).build()
        compose.activity.window.decorView.dispatchApplyWindowInsets(insets)
      }
      compose.waitForIdle()
      compose.onAllNodesWithTag("dock").assertCountEquals(if (shown) 1 else 0)
    }
  }

  @Test
  fun `display options open from the row, and go with it`() {
    stage.display = stage.options()
    show()
    compose.onNodeWithTag("display-options").assertContentDescriptionEquals("Display options").performClick()
    compose.onNodeWithTag("display:Everything").assertIsSelected()
    compose.onNodeWithTag("display:Mine").assertIsNotSelected().performClick()
    drag(Tab.Photos, -200f)
    assertGone("display-options")
    tab(Tab.Photos).performClick()
    stage.display = null
    assertGone("display-options")
  }

  @Test
  fun `what a page writes is readable in both themes`() {
    var dark by mutableStateOf(false)
    compose.setContent { Window(dark = dark) { stage.Show() } }
    for (night in listOf(false, true)) {
      dark = night
      compose.waitForIdle()
      assertEquals("dark $night", night, stage.ink!!.luminance() > .5f)
    }
  }

  // Other windows

  @Test
  fun `a tablet has both, at the bottom, 480 wide, and it does not fold`() {
    show(Tablet)
    for (tab in Standard) tab(tab).assertIsDisplayed()
    assertTrue(bounds("tab:Albums").left < bounds("tab:Spaces").left)
    val bar = bounds("dock-tabs")
    assertNear(480f, bar.width)
    assertNear(400f, (bar.left + bar.right) / 2)
    assertNear(1280f - 26, bar.bottom)
    drag(Tab.Photos, -300f)
    assertEquals(bar, bounds("dock-tabs"))
    assertNear(bar.top.value - 10, bounds("dock-row").bottom)
    tab(Tab.Library).performClick()
    assertEquals("one size on every tab", bar, bounds("dock-tabs"))
    assertGone("rail")
  }

  /** As on phones, the steady bar leaves for the field while searching, so that nothing is drawn under it. */
  @Test
  fun `on a tablet the steady bar leaves while searching, and comes back when the search ends`() {
    stage.hasSearch = true
    show(Tablet)
    tab("Search").performClick()
    assertTrue(stage.navigation.searching)
    compose.onNodeWithTag("search").assertIsDisplayed()
    assertGone("dock")
    assertGone("tab:Library")
    compose.onNodeWithTag("search-close").performClick()
    assertFalse(stage.navigation.searching)
    compose.onNodeWithTag("dock").assertIsDisplayed()
    tab(Tab.Library).performClick()
    compose.onNodeWithTag("list:Library").assertIsDisplayed()
  }

  @Test
  fun `a phone lying down has a rail with grouping and display options`() {
    stage.display = stage.options()
    show(PhoneLying)
    assertGone("dock")
    val rail = bounds("rail")
    assertNear(0f, rail.left)
    assertNear(92f, rail.width)
    for (grouping in Grouping.entries) compose.onNodeWithTag("grouping:$grouping").assertIsDisplayed()
    compose.onNodeWithTag("grouping:Years").performClick().assertIsSelected()
    compose.onNodeWithTag("display-options").assertIsDisplayed()
    assertNear(92f, bounds("list:Photos").left)
    tab(Tab.Library).performClick()
    compose.onNodeWithTag("list:Library").assertIsDisplayed()
    assertGone("grouping:Years")
    assertGone("display-options")
    for (tab in listOf(Tab.Photos, Tab.Spaces, Tab.Library)) assertNear(48f, bounds("tab:$tab").height)
  }

  @Test
  fun `the rail follows the same places`() {
    stage.hasSearch = true
    show(PhoneLying)
    tab(Tab.Albums).assertIsDisplayed()
    tab(Tab.Spaces).assertIsDisplayed()
    stage.bar = AlbumsOnly
    compose.waitForIdle()
    assertGone("tab:Spaces")
    tab("Search").performClick()
    assertTrue(stage.navigation.searching)
    assertGone("rail")
    compose.onNodeWithTag("search-close").performClick()
    assertFalse(stage.navigation.searching)
    compose.onNodeWithTag("rail").assertIsDisplayed()
  }

  @Test
  fun `right to left mirrors the dock and the rail`() {
    stage.hasSearch = true
    show(language = "ar")
    assertTrue(bounds("tab:Photos").left > bounds("tab:Library").left)
    drag(Tab.Photos, -200f)
    assertNear(392f, bounds("dock-tabs").right)
    assertNear(20f, bounds("dock-search").left)
  }

  @Test
  fun `the rail stands at the start`() {
    show(PhoneLying, language = "ar")
    assertNear(915f, bounds("rail").right)
  }

  @Test
  fun `the largest font stays in its place`() {
    stage.hasSearch = true
    show(DpSize(320.dp, 640.dp), fontScale = 2f, language = "de")
    // Five places on the narrowest phone: the Library, Albums, Spaces, Collections and Search.
    for (text in listOf("Fotos", "Bibliothek", "Alben", "Spaces", "Sammlungen", "Suche")) {
      for (node in compose.onAllNodesWithTextIn(text)) {
        val box = node.getBoundsInRoot()
        if (box.top > 320.dp) assertTrue("$text $box", box.width <= 70.dp && box.left >= 20.dp && box.right <= 300.dp)
      }
    }
    for (tab in listOf(Tab.Photos, Tab.Albums, Tab.Spaces, Tab.Library, "Search")) assertTrue("$tab", bounds("tab:$tab").right <= 301.dp)
    tab("Search").assertIsDisplayed()
  }

  private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTextIn(text: String): List<SemanticsNodeInteraction> {
    val all = onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true)
    return all.fetchSemanticsNodes().indices.map { all[it] }
  }

  // Back

  @Test
  fun `back goes from another tab to Photos, and from Photos out`() {
    show()
    assertFalse(canGoBack())
    tab(Tab.Library).performClick()
    assertTrue(canGoBack())
    back()
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    assertFalse(canGoBack())
  }

  @Test
  fun `back leaves selection, then search, then the tab, and a page before all of them`() {
    stage.hasSearch = true
    show()
    stage.selecting = true
    stage.navigation = stage.navigation.push(Route.Settings)
    compose.waitForIdle()
    back()
    assertEquals(emptyList<Any>(), stage.navigation.pages)
    assertTrue("what lies under the page stays", stage.selecting)
    back()
    assertFalse(stage.selecting)
    stage.navigation = Navigation(Tab.Library, SearchAt(Tab.Library, 0, Page.rootOf(Tab.Library), "{}"))
    back()
    assertEquals(Navigation(Tab.Library), stage.navigation)
    back()
    assertEquals(Tab.Photos, stage.navigation.tab)
    assertFalse(canGoBack())
  }

  @Test
  fun `a back gesture follows the finger, comes back when let go, and leaves when done`() {
    show()
    stage.navigation = stage.navigation.push(Route.Settings).push(Route.Logs)
    compose.waitForIdle()
    compose.onNodeWithTag("page:Logs").assertIsDisplayed()
    compose.onNodeWithTag("page:Settings").assertIsNotDisplayed()
    val dispatcher = compose.activity.onBackPressedDispatcher
    compose.runOnIdle {
      dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
      dispatcher.dispatchOnBackProgressed(BackEventCompat(100f, 400f, .5f, BackEventCompat.EDGE_LEFT))
    }
    compose.waitForIdle()
    val pulled = seen("page:Logs").width
    assertTrue("$pulled", pulled < 412.dp && pulled > 370.dp)
    compose.onNodeWithTag("page:Settings").assertIsDisplayed()
    compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
    compose.waitForIdle()
    assertNear(412f, seen("page:Logs").width)
    assertEquals(2, stage.navigation.pages.size)
    compose.runOnIdle {
      dispatcher.dispatchOnBackStarted(BackEventCompat(412f, 400f, 0f, BackEventCompat.EDGE_RIGHT))
      dispatcher.dispatchOnBackProgressed(BackEventCompat(300f, 400f, .4f, BackEventCompat.EDGE_RIGHT))
      dispatcher.onBackPressed()
    }
    compose.waitForIdle()
    assertEquals(listOf(Route.Settings), stage.navigation.pages.map { it.route })
    assertGone("page:Logs")
    compose.onNodeWithTag("page:Settings").assertIsDisplayed()
  }

  @Test
  fun `a back gesture on a tab shows Photos under it`() {
    stage.navigation = Navigation(Tab.Library)
    show()
    assertEquals(setOf(Tab.Library), stage.composed)
    val dispatcher = compose.activity.onBackPressedDispatcher
    compose.runOnIdle {
      dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
      dispatcher.dispatchOnBackProgressed(BackEventCompat(100f, 400f, .6f, BackEventCompat.EDGE_LEFT))
    }
    compose.waitForIdle()
    assertTrue(seen("list:Library").width < 412.dp)
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
    compose.waitForIdle()
    assertNear(412f, seen("list:Library").width)
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
    assertEquals(Tab.Library, stage.navigation.tab)
    compose.runOnIdle {
      dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
      dispatcher.dispatchOnBackProgressed(BackEventCompat(100f, 400f, .6f, BackEventCompat.EDGE_LEFT))
      dispatcher.onBackPressed()
    }
    compose.waitForIdle()
    assertEquals(Tab.Photos, stage.navigation.tab)
    tab(Tab.Library).performClick()
    compose.waitForIdle()
    assertNear(412f, seen("list:Library").width)
  }

  @Test
  fun `back twice while a page still leaves does not leave the app`() {
    show()
    stage.navigation = stage.navigation.push(Route.Settings)
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.mainClock.advanceTimeBy(64)
    assertTrue(compose.runOnUiThread { compose.activity.onBackPressedDispatcher.hasEnabledCallbacks() })
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    assertFalse(canGoBack())
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
  }

  // Pages

  @Test
  fun `a page covers the tabs, which are neither drawn nor shown`() {
    show()
    stage.navigation = stage.navigation.push(Route.Logs)
    compose.waitForIdle()
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
    compose.onNodeWithTag("dock").assertIsNotDisplayed()
    assertFalse(compose.runOnIdle { stage.hosts.getValue(Tab.Photos).isShown })
    back()
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    assertTrue(compose.runOnIdle { stage.hosts.getValue(Tab.Photos).isShown })
  }

  @Test
  fun `what lies over everything is left first, and what it covers is neither drawn nor told`() {
    show()
    stage.navigation = stage.navigation.push(Route.Logs)
    stage.hasOver = true
    compose.waitForIdle()
    compose.onNodeWithTag("over").assertIsDisplayed()
    compose.onNodeWithText("Logs null false").assertIsDisplayed()
    compose.runOnIdle { stage.over!!.covers = true }
    compose.onNodeWithText("Logs null false").assertIsNotDisplayed()
    compose.runOnIdle { stage.over!!.covers = false }
    back()
    assertGone("over")
    assertEquals("the page stays", 1, stage.navigation.pages.size)
    back()
    stage.hasOver = true
    compose.runOnIdle { stage.over!!.covers = true }
    compose.onNodeWithTag("list:Photos").assertIsNotDisplayed()
  }

  @Test
  fun `a wide window gives settings two panes`() {
    show(Tablet)
    stage.navigation = stage.navigation.push(Route.Settings).openSection(Route.Logs, beside = true)
    compose.onNodeWithText("Settings Logs true").assertIsDisplayed()
    back()
    assertEquals(emptyList<Any>(), stage.navigation.pages)
  }

  // Read-only

  @Test
  fun `holding the picture toggles read-only mode, which leaves Photos alone`() {
    stage.hasSearch = true
    show()
    tab(Tab.Library).performClick()
    stage.navigation = stage.navigation.push(Route.Settings)
    back()
    compose.onNodeWithTag("account").performTouchInput { longClick() }
    compose.waitForIdle()
    assertTrue(stage.readOnly)
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    for (tab in listOf(Tab.Spaces, Tab.Library, "Search")) tab(tab).assertIsNotEnabled().performClick()
    tab(Tab.Photos).assertIsEnabled()
    assertEquals(Navigation(nextPage = 1), stage.navigation)
    compose.onNodeWithText("Read-only mode enabled. Long-press the user avatar icon to exit.").assertIsDisplayed()
    assertEquals(false, compose.runOnIdle { stage.hosts.getValue(Tab.Photos).policy.canSelect })
    compose.onNodeWithTag("account").performTouchInput { longClick() }
    compose.mainClock.autoAdvance = false
    compose.mainClock.advanceTimeBy(600)
    compose.onNodeWithText("Read-only mode disabled").assertIsDisplayed()
    compose.mainClock.autoAdvance = true
    compose.mainClock.advanceTimeBy(3000)
    assertGone("read-only")
    tab(Tab.Library).assertIsEnabled()
  }

  @Test
  fun `read-only disables the same places on the rail and on a tablet, whichever holds the place`() {
    stage.readOnly = true
    stage.hasSearch = true
    show(PhoneLying)
    for (bar in listOf(null, SpacesOnly, AlbumsOnly)) {
      stage.bar = bar
      tab(Tab.Photos).assertIsEnabled()
      for (tab in (bar ?: listOf(Tab.Albums, Tab.Spaces, Tab.Library)) + "Search") tab(tab).assertIsNotEnabled()
    }
  }

  @Test
  fun `a start in read-only mode shows Photos, wherever it was left`() {
    stage.navigation = Navigation(Tab.Library, SearchAt(Tab.Library, 0, Page.rootOf(Tab.Library), "{}"))
    stage.readOnly = true
    stage.hasSearch = true
    show()
    compose.onNodeWithTag("list:Photos").assertIsDisplayed()
    assertGone("search")
    assertFalse("and back leaves", canGoBack())
  }

  // Header

  @Test
  fun `the header names the tab, or says what its page says`() {
    show()
    compose.onNodeWithTag("title").assertContentDescriptionEquals("Library").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    compose.runOnIdle { stage.hosts.getValue(Tab.Photos).title = TabTitle("3 March", "2025", order = 5, kind = 1) }
    compose.onNodeWithTag("title").assertContentDescriptionEquals("3 March, 2025")
    assertEquals("pages start under it", 8.dp + 60.dp + 24.dp, compose.runOnIdle { stage.hosts.getValue(Tab.Photos).room.top })
  }

  @Test
  fun `a larger font makes the header higher, and pages start lower`() {
    show(fontScale = 2f)
    val room = compose.runOnIdle { stage.hosts.getValue(Tab.Photos).room.top }
    assertTrue("$room", room > 100.dp)
    compose.runOnIdle { stage.hosts.getValue(Tab.Photos).title = TabTitle("Wednesday, 30 September to 2 October", "2025") }
    compose.waitForIdle()
    val title = bounds("title")
    assertTrue("$title $room", title.bottom <= room)
  }

  @Test
  fun `offline is one quiet mark, and the server coming back says nothing`() {
    show()
    assertGone("offline")
    stage.connection = Connection.Offline
    compose.onNodeWithText("Offline").assertIsDisplayed()
    stage.connection = Connection.Fine
    compose.waitForIdle()
    assertGone("offline")
  }

  @Test
  fun `a connection that needs the user leads to the account`() {
    stage.connection = Connection.NeedsAttention
    show()
    compose.onNodeWithTag("attention").assertContentDescriptionEquals("The connection needs your attention").performClick()
    assertEquals(1, stage.accounts)
  }

  @Test
  fun `the account says who it is, how backup is doing and that there is news`() {
    stage.backup = BackupSlot(BackupBadge.Waiting, "Waiting for Wi-Fi") { }
    stage.hasNotice = true
    show()
    compose.onNodeWithTag("account").assertContentDescriptionEquals("Logged in as Anna")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Waiting for Wi-Fi. NEW VERSION AVAILABLE")).performClick()
    assertEquals(1, stage.accounts)
    val touch = bounds("account")
    assertTrue(touch.width >= 48.dp && touch.height >= 48.dp)
  }

  @Test
  fun `every backup badge can be shown`() {
    show()
    for (badge in listOf(BackupBadge.Off, BackupBadge.Working(null), BackupBadge.Working(.4f), BackupBadge.Waiting, BackupBadge.Attention, BackupBadge.Failing, BackupBadge.Done)) {
      stage.backup = BackupSlot(badge, "$badge") { }
      compose.onNodeWithTag("account").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "$badge"))
    }
  }

  @Test
  fun `the sync line comes late, where the photos begin, and moves nothing`() {
    show()
    val before = listOf("title", "account", "list:Photos", "dock-tabs").map(::bounds)
    compose.mainClock.autoAdvance = false
    fun sync(on: Boolean) {
      compose.runOnIdle { stage.syncing = on }
      pass(32)
    }
    sync(true)
    pass(340)
    assertGone("sync-line")
    pass(400)
    compose.onNodeWithTag("sync-line").assertIsDisplayed()
    assertNear(8f + 60f + 24f - 3f, bounds("sync-line").top)
    assertNear(2f, bounds("sync-line").height)
    assertEquals(before, listOf("title", "account", "list:Photos", "dock-tabs").map(::bounds))
    sync(false)
    pass(1000)
    assertGone("sync-line")
    sync(true)
    pass(200)
    sync(false)
    pass(1000)
    assertGone("sync-line")
  }
}
