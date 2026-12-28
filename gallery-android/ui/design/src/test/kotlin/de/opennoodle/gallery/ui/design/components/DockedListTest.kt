package de.opennoodle.gallery.ui.design.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.Host
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DockedListTest {
  @get:Rule val compose = createComposeRule()

  private var isThere by mutableStateOf(true)
  private var isSearched by mutableStateOf(false)
  private var room: Dp? = null

  private fun show(dock: PageDock?) {
    compose.setContent {
      Host { CompositionLocalProvider(LocalPageDock provides dock) { if (isThere) room = dockedListRoom(isSearched) } }
    }
    compose.waitForIdle()
  }

  @Test
  fun `a list stands over the dock and clears it, or the field while it is searched, until it goes`() {
    val dock = PageDock().apply { tabs = 120.dp }
    show(dock)
    assertTrue(dock.isShown)
    assertEquals(120.dp, room)
    compose.runOnIdle { isSearched = true }
    compose.waitForIdle()
    assertEquals(72.dp, room)
    assertTrue("back in the dock when the search ends", dock.wanted)
    compose.runOnIdle { isThere = false }
    compose.waitForIdle()
    assertFalse(dock.wanted)
  }

  @Test
  fun `where there is no dock it leaves no room for one`() {
    // A phone lying down has its rail.
    show(PageDock())
    assertEquals(0.dp, room)
  }

  @Test
  fun `a tab's own first page has no dock of a page`() {
    show(null)
    assertEquals(0.dp, room)
    compose.runOnIdle { isSearched = true }
    compose.waitForIdle()
    assertEquals(72.dp, room)
  }

  @Test
  fun `what is said in the middle of the page stands above the field and the keyboard`() {
    compose.setContent { Host { EmptyState(Icons.Search, "No results", null, Modifier.aboveDock(300.dp)) } }
    val page = compose.onRoot().getBoundsInRoot()
    val text = compose.onNodeWithText("No results").getBoundsInRoot()
    assertTrue("$text in $page", text.bottom <= page.bottom - 300.dp)
  }
}
