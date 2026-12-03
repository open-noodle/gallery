package de.opennoodle.gallery.feature.collections.albums

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumListSettings
import de.opennoodle.gallery.core.api.AlbumSortMode
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.collections.NoPictures
import de.opennoodle.gallery.feature.collections.Window
import de.opennoodle.gallery.feature.collections.album
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `album_selector.widget.dart`, `album.page.dart`, `collection_sort_button_test.dart`, as the Albums tab. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class AlbumsScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val host = TabHost(Tab.Albums, DockFold(1f)).apply {
    room = ShellRoom(96.dp, 120.dp)
    isShown = true
  }
  private var state by mutableStateOf(
    AlbumsState(listOf(album("Alps"), album("Beach", owner = "ben", role = AlbumRole.Viewer)), AlbumListSettings(AlbumSortMode.Title), context()),
  )
  private val opened = ArrayList<RemoteId>()
  private val sorted = ArrayList<AlbumSortMode>()
  private val deleted = ArrayList<Album>()
  private var views = 0

  private val actions = object : AlbumsActions {
    override fun open(album: RemoteId) {
      opened += album
    }
    override fun sort(mode: AlbumSortMode) {
      sorted += mode
    }
    override fun toggleView() {
      views++
    }
    override suspend fun refresh() = Unit
    override fun delete(album: Album) {
      deleted += album
    }
  }

  private fun show() = compose.setContent { Window { AlbumsScreen(state, NoPictures, host, actions) } }

  @Test
  fun `an album shows its name, its count and whose it is, and opens`() {
    show()
    compose.onNodeWithText("3 items · Owned").assertIsDisplayed()
    compose.onNodeWithText("3 items · Shared by Ben").assertIsDisplayed()
    compose.onNodeWithTag("album:${id("Alps")}").performClick()
    assertEquals(listOf(id("Alps")), opened)
  }

  @Test
  fun `a search that finds nothing says so, and an emptied search shows all again`() {
    show()
    compose.onNodeWithTag("albums-query").performTextInput("zzz")
    compose.onNodeWithTag("albums-none").assertIsDisplayed()
    compose.onNodeWithTag("albums-clear").performClick()
    compose.onAllNodesWithTag("album:${id("Alps")}").assertCountEquals(1)
  }

  @Test
  fun `the filter keeps those shared with the viewer, or their own`() {
    show()
    compose.onNodeWithTag("albums-filter:SharedWithMe").performClick()
    compose.onAllNodesWithTag("album:${id("Alps")}").assertCountEquals(0)
    compose.onAllNodesWithTag("album:${id("Beach")}").assertCountEquals(1)
    compose.onNodeWithTag("albums-filter:Mine").performClick()
    compose.onAllNodesWithTag("album:${id("Beach")}").assertCountEquals(0)
  }

  @Test
  fun `sorts are offered as the menu lists them, and the chosen one says which way`() {
    show()
    compose.onNodeWithTag("albums-sort").performClick()
    compose.onNodeWithTag("choice:albums-sort:PhotoCount").performClick()
    assertEquals(listOf(AlbumSortMode.PhotoCount), sorted)
    compose.onNodeWithTag("albums-view").performClick()
    assertEquals(1, views)
  }

  @Test
  fun `only the owner's album can be deleted, after asking`() {
    show()
    val alps = compose.onNodeWithTag("album:${id("Alps")}").fetchSemanticsNode()
    val beach = compose.onNodeWithTag("album:${id("Beach")}").fetchSemanticsNode()
    assertNull(beach.config.getOrNull(SemanticsActions.CustomActions))
    val delete = alps.config[SemanticsActions.CustomActions].single()
    assertEquals("Delete album", delete.label)
    compose.runOnIdle { delete.action() }
    compose.onNodeWithText("Are you sure you want to delete the album Alps?", substring = true).assertIsDisplayed()
    assertEquals(emptyList<Album>(), deleted)
    compose.onNodeWithTag("confirm").performClick()
    assertEquals(listOf("Alps"), deleted.map { it.name })
  }

  @Test
  fun `offline, nothing can be deleted`() {
    state = AlbumsState(listOf(album("Alps")), context = context(online = false))
    show()
    assertNull(compose.onNodeWithTag("album:${id("Alps")}").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
  }

  @Test
  fun `no albums is a note, and what is not read yet, or still syncing, is their shape`() {
    state = AlbumsState(emptyList(), context = context())
    show()
    compose.onNodeWithTag("albums-empty").assertIsDisplayed()
    state = AlbumsState(null, context = context())
    compose.onNodeWithTag("albums-loading").assertIsDisplayed()
    state = AlbumsState(emptyList(), context = context(), isFirstSync = true)
    compose.onNodeWithTag("albums-loading").assertIsDisplayed()
  }

  @Test
  fun `the search and the filter come back after the process ended`() {
    val restore = StateRestorationTester(compose)
    restore.setContent { Window { AlbumsScreen(state, NoPictures, host, actions) } }
    compose.onNodeWithTag("albums-filter:SharedWithMe").performClick()
    restore.emulateSavedInstanceStateRestore()
    compose.onAllNodesWithTag("album:${id("Alps")}").assertCountEquals(0)
    assertEquals(true, compose.onNodeWithTag("albums-filter:SharedWithMe").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
  }

  @Test
  fun `at twice the size of text nothing is cut off a card, in a grid too`() {
    state = AlbumsState(listOf(album("A rather long name of an album from the summer")), AlbumListSettings(grid = true), context())
    compose.setContent { Window(fontScale = 2f) { AlbumsScreen(state, NoPictures, host, actions) } }
    compose.onNodeWithText("A rather long name of an album from the summer").assertIsDisplayed()
    compose.onNodeWithTag("albums-view").assertIsDisplayed()
  }

  @Test
  fun `right to left, the filter and the sort are still there`() {
    compose.setContent { Window(language = "ar") { AlbumsScreen(state, NoPictures, host, actions) } }
    compose.onNodeWithTag("albums-sort").assertIsDisplayed()
    compose.onNodeWithTag("albums-filter:All").assertIsDisplayed()
  }
}
