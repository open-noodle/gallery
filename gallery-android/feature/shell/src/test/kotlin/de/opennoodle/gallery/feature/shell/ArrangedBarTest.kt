package de.opennoodle.gallery.feature.shell

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The bar as the user arranged it, each place of it a tab. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1400dp-h1400dp-mdpi")
class ArrangedBarTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val stage = ShellStage().apply { hasSearch = true }

  private fun show(size: DpSize = Phone) {
    compose.setContent { Window(size) { stage.Show() } }
    compose.waitForIdle()
  }

  private fun tab(tab: Any) = compose.onNodeWithTag("tab:$tab")

  private fun go(tab: Tab) {
    tab(tab).performClick()
    compose.waitForIdle()
  }

  private fun left(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().left

  private fun assertGone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  /** The places of the dock, left to right. */
  private fun dock(vararg places: Any) {
    for (place in places) tab(place).assertIsDisplayed()
    val lefts = places.map { left("tab:$it") }
    assertEquals("in this order: ${places.toList()}", lefts.sorted(), lefts)
  }

  // Given a phone's bar arranged with People and Albums, when it is shown, then the Library is first and Search last, and what
  // is not in it is not there.
  @Test
  fun `the bar is as it was arranged, the Library first and Search last`() {
    stage.bar = listOf(Tab.People, Tab.Albums)
    show()
    dock(Tab.Photos, Tab.People, Tab.Albums, "Search")
    for (gone in listOf(Tab.Spaces, Tab.Library)) assertGone("tab:$gone")
  }

  // Given People in the bar, when it is tapped, then its page is a tab: the mark and its name in the header with its actions,
  // no bar of its own, its list beneath the header and the dock over it.
  @Test
  fun `a place of the bar is a tab, with the mark and its name`() {
    stage.bar = listOf(Tab.People)
    show()
    go(Tab.People)
    assertEquals(Tab.People, stage.navigation.tab)
    tab(Tab.People).assertIsSelected()
    compose.onNodeWithTag("home-mark").assertIsDisplayed()
    compose.onNodeWithTag("title").assertContentDescriptionEquals("People")
    compose.onNodeWithTag("action:People").assertIsDisplayed()
    assertGone("page-bar")
    assertGone("account")
    val top = compose.onNodeWithTag("top:People", useUnmergedTree = true).getUnclippedBoundsInRoot()
    val header = compose.onNodeWithTag("title", useUnmergedTree = true).getUnclippedBoundsInRoot()
    assertTrue("the list begins below the header: ${top.bottom} ${header.bottom}", top.bottom > header.bottom)
    compose.onNodeWithTag("dock").assertIsDisplayed()
    assertTrue("no page was pushed", stage.navigation.pages.isEmpty())
  }

  // Given People shown, when back is pressed, then the Library is shown; when People is tapped again, then it starts anew.
  @Test
  fun `back leads to the Library, and a tap again starts the place anew`() {
    stage.bar = listOf(Tab.People)
    show()
    go(Tab.People)
    assertEquals(1, stage.placeStarts[Tab.People])
    go(Tab.People)
    assertEquals(2, stage.placeStarts[Tab.People])
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
    assertEquals(Tab.Photos, stage.navigation.tab)
  }

  // Given places the server lacks, when the bar is shown, then they are not in it; once the server has them, they are.
  @Test
  fun `a place the server lacks is left out until it has it`() {
    stage.bar = listOf(Tab.Spaces, Tab.Cleanup, Tab.Map)
    stage.capabilities = Stock
    show()
    dock(Tab.Photos, Tab.Map, "Search")
    assertGone("tab:Spaces")
    assertGone("tab:Cleanup")
    compose.runOnIdle {
      stage.capabilities = Gallery
      stage.hasCleanup = true
    }
    compose.waitForIdle()
    dock(Tab.Photos, Tab.Spaces, Tab.Cleanup, Tab.Map, "Search")
  }

  // Given a phone's bar and a wide window's arranged apart, when each window is shown, then each has its own.
  @Test
  fun `a wide window has its own arrangement`() {
    stage.bar = listOf(Tab.People)
    stage.barWide = listOf(Tab.Favorites, Tab.Albums, Tab.Library)
    show(Tablet)
    dock(Tab.Photos, Tab.Favorites, Tab.Albums, Tab.Library, "Search")
    assertGone("tab:People")
    go(Tab.Favorites)
    compose.onNodeWithTag("title").assertContentDescriptionEquals("Favorites")
  }

  @Test
  fun `never arranged, the bar is as it came`() {
    show()
    dock(Tab.Photos, Tab.Albums, Tab.Spaces, Tab.Library, "Search")
    stage.capabilities = Stock
    compose.waitForIdle()
    dock(Tab.Photos, Tab.Albums, Tab.Library, "Search")
  }
}
