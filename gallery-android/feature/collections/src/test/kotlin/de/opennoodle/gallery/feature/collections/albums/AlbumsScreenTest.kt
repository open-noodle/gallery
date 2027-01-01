package de.opennoodle.gallery.feature.collections.albums

import de.opennoodle.gallery.feature.collections.tag
import de.opennoodle.gallery.core.api.AlbumTags
import androidx.compose.ui.unit.DpSize
import de.opennoodle.gallery.core.api.AlbumFilter
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.width
import de.opennoodle.gallery.core.model.collections.CardDensity
import org.junit.Assert.assertTrue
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
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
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
  private val sizes = ArrayList<CardDensity>()
  private val chosen = ArrayList<RemoteId?>()

  private val actions = object : AlbumsActions {
    override fun open(album: RemoteId) {
      opened += album
    }
    override fun sort(mode: AlbumSortMode) {
      sorted += mode
    }
    override fun choose(tag: RemoteId?) {
      chosen += tag
    }
    override fun toggleView() {
      views++
    }
    override suspend fun refresh() = Unit
    override fun delete(album: Album) {
      deleted += album
    }
    override fun density(to: CardDensity) {
      sizes += to
      state = AlbumsState(state.albums, state.list, state.context, density = to)
    }
  }

  /** The page with the bar's buttons over it, as the shell shows them. */
  @Composable
  private fun Screen() = Column {
    Row { host.actions?.invoke(this) }
    AlbumsScreen(state, NoPictures, host, actions, search = search)
  }

  /** The list's search, as App holds it: the field at the bottom writes it. */
  private val search = ListSearch()

  private fun show() = compose.setContent { Window { Screen() } }

  @Test
  fun `an album shows its name, its count and whose it is, and opens`() {
    show()
    compose.onNodeWithText("3 items · Owned").assertIsDisplayed()
    compose.onNodeWithText("3 items · Shared by Ben").assertIsDisplayed()
    compose.onNodeWithTag("album:${id("Alps")}").performClick()
    assertEquals(listOf(id("Alps")), opened)
  }

  @Test
  fun `a search that finds nothing says so, and All albums shows all again with the search still open`() {
    show()
    compose.onAllNodesWithTag("albums-query").assertCountEquals(0)
    compose.runOnIdle {
      search.follow(SearchedList.Albums)
      search.set(ListQuery("zzz"))
    }
    compose.onNodeWithTag("albums-filter:Mine").performClick()
    compose.onNodeWithTag("albums-none").assertIsDisplayed()
    compose.onNodeWithTag("albums-all").performClick()
    compose.onAllNodesWithTag("album:${id("Alps")}").assertCountEquals(1)
    compose.onAllNodesWithTag("album:${id("Beach")}").assertCountEquals(1)
    assertEquals("the search stays open, with nothing in it", ListQuery(), search.open.value?.query)
  }

  @Test
  fun `the list's search keeps the sort, and another list's search is not this one's`() {
    state = AlbumsState(listOf(album("Kyoto trip"), album("Alps"), album("Kyto"), album("Lisbon")), AlbumListSettings(AlbumSortMode.Title), context())
    show()
    compose.runOnIdle {
      search.follow(SearchedList.Spaces)
      search.set(ListQuery("kyto"))
    }
    compose.onAllNodesWithTag("album:${id("Alps")}").assertCountEquals(1)
    compose.runOnIdle {
      search.follow(SearchedList.Albums)
      search.set(ListQuery("kyto"))
    }
    compose.onAllNodesWithTag("album:${id("Alps")}").assertCountEquals(0)
    assertTrue(compose.onNodeWithTag("album:${id("Kyoto trip")}").getBoundsInRoot().top < compose.onNodeWithTag("album:${id("Kyto")}").getBoundsInRoot().top)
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
    compose.onNodeWithTag("albums-sort").performClick()
    compose.onNodeWithTag("albums-view:List").assertIsSelected()
    compose.onNodeWithTag("albums-view:Grid").performClick()
    assertEquals(1, views)
  }

  @Test
  fun `the filter has a line of its own, and the order and the look are in the options at the top, beside the plus`() {
    show()
    val options = compose.onNodeWithTag("albums-sort").getBoundsInRoot()
    val row = compose.onNodeWithTag("albums-filter").getBoundsInRoot()
    assertTrue("options above the filter", options.bottom <= row.top)
    val all = compose.onNodeWithTag("albums-filter:All").getBoundsInRoot()
    val last = compose.onNodeWithTag("albums-filter:${AlbumFilter.entries.last().name}").getBoundsInRoot()
    assertEquals(row.left.value, all.left.value, 1f)
    assertEquals(row.right.value, last.right.value, 1f)
    compose.onAllNodesWithTag("albums-view").assertCountEquals(0)
  }

  @Test
  fun `each filter is one line and all are as tall, also on a narrow phone with larger words`() {
    compose.setContent { Window(size = DpSize(360.dp, 780.dp), fontScale = 1.15f) { Screen() } }
    val heights = AlbumFilter.entries.map { compose.onNodeWithTag("albums-filter:${it.name}").getBoundsInRoot().let { b -> b.bottom - b.top } }
    assertEquals(heights.toString(), 1, heights.distinct().size)
    assertTrue(heights.toString(), heights.first() <= 48.dp)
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
    restore.setContent { Window { Screen() } }
    compose.onNodeWithTag("albums-filter:SharedWithMe").performClick()
    restore.emulateSavedInstanceStateRestore()
    compose.onAllNodesWithTag("album:${id("Alps")}").assertCountEquals(0)
    assertEquals(true, compose.onNodeWithTag("albums-filter:SharedWithMe").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
  }

  @Test
  fun `at twice the size of text nothing is cut off a card, in a grid too`() {
    state = AlbumsState(listOf(album("A rather long name of an album from the summer")), AlbumListSettings(grid = true), context())
    compose.setContent { Window(fontScale = 2f) { Screen() } }
    compose.onNodeWithText("A rather long name of an album from the summer").assertIsDisplayed()
    compose.onNodeWithTag("albums-sort").assertIsDisplayed()
  }

  @Test
  fun `right to left, the filter and the sort are still there`() {
    compose.setContent { Window(language = "ar") { Screen() } }
    compose.onNodeWithTag("albums-sort").assertIsDisplayed()
    compose.onNodeWithTag("albums-filter:All").assertIsDisplayed()
  }

  private fun grid(density: CardDensity = CardDensity.Medium) {
    state = AlbumsState(state.albums, state.list.copy(grid = true), state.context, density = density)
  }

  @Test
  fun `pinched apart the album cards get larger, one to a row on a phone`() {
    grid()
    show()
    val medium = compose.onNodeWithTag("album:${id("Alps")}").getBoundsInRoot().width
    compose.onNodeWithTag("albums").performTouchInput { pinch(center - Offset(30f, 0f), center - Offset(180f, 0f), center + Offset(30f, 0f), center + Offset(180f, 0f), 400) }
    compose.waitForIdle()
    assertEquals(listOf(CardDensity.Large), sizes)
    assertTrue(compose.onNodeWithTag("album:${id("Alps")}").getBoundsInRoot().width > medium * 1.8f)
  }

  @Test
  fun `small album cards show the name only, and say the rest`() {
    grid(CardDensity.Small)
    show()
    compose.onAllNodesWithText("3 items · Owned", useUnmergedTree = true).assertCountEquals(0)
    val said = compose.onNodeWithTag("album:${id("Alps")}").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
    assertEquals("Alps, 3 items · Owned", said)
  }

  @Test
  fun `the size is chosen in the sort sheet while the albums are cards, not while they are a list`() {
    grid()
    show()
    compose.onNodeWithTag("albums-sort").performClick()
    compose.onNodeWithTag("card-density:Medium").assertIsSelected()
    compose.onNodeWithTag("card-density:Small").performClick()
    assertEquals(listOf(CardDensity.Small), sizes)
  }

  @Test
  fun `a list has no sizes`() {
    show()
    compose.onNodeWithTag("albums-sort").performClick()
    compose.onAllNodesWithTag("card-density").assertCountEquals(0)
  }

  // Pinning (specs/2026-12-15-native-album-pinning-design.md)

  private fun top(name: String) = compose.onNodeWithTag("album:${id(name)}").getBoundsInRoot().top

  /** Title order would be Alps, Beach, Cliffs, Dunes; Dunes (theirs) and Cliffs (mine) are pinned. */
  private fun pinnedFour() {
    state = AlbumsState(
      listOf(
        album("Alps", description = "trip"), album("Beach", owner = "ben", role = AlbumRole.Viewer), album("Cliffs", description = "trip", pinned = true),
        album("Dunes", owner = "ben", role = AlbumRole.Viewer, description = "trip", pinned = true),
      ),
      AlbumListSettings(AlbumSortMode.Title), context(),
    )
  }

  @Test
  fun `pinned albums come first under every filter, and a search keeps them first`() {
    pinnedFour()
    show()
    val all = listOf("Cliffs", "Dunes", "Alps", "Beach").map(::top)
    assertEquals(all.sorted(), all)
    compose.onNodeWithTag("albums-filter:Mine").performClick()
    assertTrue(top("Cliffs") < top("Alps"))
    compose.onNodeWithTag("albums-filter:SharedWithMe").performClick()
    assertTrue(top("Dunes") < top("Beach"))
    compose.onNodeWithTag("albums-filter:All").performClick()
    compose.runOnIdle {
      search.follow(SearchedList.Albums)
      search.set(ListQuery("trip"))
    }
    // Alps, Cliffs and Dunes are trips; Beach is not.
    compose.onAllNodesWithTag("album:${id("Beach")}").assertCountEquals(0)
    val found = listOf("Cliffs", "Dunes", "Alps").map(::top)
    assertEquals(found.sorted(), found)
  }

  @Test
  fun `a pinned album has the pin in the list, after its name, and says so`() {
    pinnedFour()
    show()
    compose.onAllNodesWithTag("album-pinned", useUnmergedTree = true).assertCountEquals(2)
    for (name in listOf("Cliffs", "Dunes")) {
      val said = compose.onNodeWithTag("album:${id(name)}").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
      assertEquals(name, listOf("Pinned album"), said)
    }
    assertNull(compose.onNodeWithTag("album:${id("Alps")}").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
    val pin = compose.onAllNodesWithTag("album-pinned", useUnmergedTree = true)[0].getBoundsInRoot()
    val name = compose.onNodeWithText("Cliffs", useUnmergedTree = true).getBoundsInRoot()
    assertTrue("after the name", pin.left >= name.right)
  }

  @Test
  fun `a pinned album has the pin on its cover in a grid, top right, and says so`() {
    pinnedFour()
    grid()
    show()
    compose.onAllNodesWithTag("album-pinned", useUnmergedTree = true).assertCountEquals(2)
    val said = compose.onNodeWithTag("album:${id("Cliffs")}").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    assertEquals(listOf("Pinned album"), said)
    assertNull(compose.onNodeWithTag("album:${id("Alps")}").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
    val card = compose.onNodeWithTag("album:${id("Cliffs")}").getBoundsInRoot()
    val pin = compose.onAllNodesWithTag("album-pinned", useUnmergedTree = true)[0].getBoundsInRoot()
    assertEquals("6 dp from the right", card.right - 6.dp, pin.right)
    assertEquals("6 dp from the top", card.top + 6.dp, pin.top)
  }

  @Test
  fun `the tags of the albums are a row of choices, and the one that is on is off again when tapped`() {
    val tags = AlbumTags(listOf(tag("Trips", "Alps"), tag("Photos only")))
    state = AlbumsState(state.albums, state.list, context(tags = true), tags = tags)
    show()
    compose.onAllNodesWithTag("albums-tag:Photos only").assertCountEquals(0)
    compose.onNodeWithTag("albums-tag:Trips").performClick()
    compose.runOnIdle { state = AlbumsState(state.albums, state.list, state.context, tags = tags, chosen = id("Trips")) }
    compose.onNodeWithTag("albums-tag:Trips").assertIsSelected()
    compose.onAllNodesWithTag("album:${id("Beach")}").assertCountEquals(0)
    compose.onNodeWithTag("albums-tag:Trips").performClick()
    assertEquals(listOf(id("Trips"), null), chosen)
  }

  @Test
  fun `without tags there is no row`() {
    show()
    compose.onAllNodesWithTag("albums-tags").assertCountEquals(0)
  }
}
