package de.opennoodle.gallery.feature.collections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumListSettings
import de.opennoodle.gallery.core.api.AlbumSortMode
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.ListToken
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.feature.collections.albums.AlbumsActions
import de.opennoodle.gallery.feature.collections.albums.AlbumsScreen
import de.opennoodle.gallery.feature.collections.albums.AlbumsState
import de.opennoodle.gallery.feature.collections.spaces.SpacesActions
import de.opennoodle.gallery.feature.collections.spaces.SpacesScreen
import de.opennoodle.gallery.feature.collections.spaces.SpacesState
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The Albums and Spaces lists while they are searched (search spec 4.7, table 2), light, dark and at 1.5 times the text: Albums with
 * its filter row and what "kyto" keeps in the list's sort; Spaces with its filter row, an owner's token and the count "of how many".
 * The field itself is search's, drawn by the shell over the page.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class ListSearchPicturesTest {
  @get:Rule val compose = createComposeRule()

  private val host = TabHost(Tab.Albums, DockFold(1f)).apply {
    room = ShellRoom(24.dp, 24.dp)
    isShown = true
  }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, dark: Boolean = false, fontScale: Float = 1f, content: @Composable () -> Unit) {
    compose.setContent { Window(Phone, dark, fontScale) { content() } }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private val albums = AlbumsState(
    listOf(album("Kyoto trip", lastAt = NOW), album("Lisbon", owner = "ben", lastAt = NOW - DAY), album("Kyto temples", lastAt = NOW - 2 * DAY), album("Alps", lastAt = NOW - 3 * DAY)),
    AlbumListSettings(AlbumSortMode.MostRecent, grid = false), context(),
  )

  private val albumActions = object : AlbumsActions {
    override fun open(album: RemoteId) = Unit
    override fun sort(mode: AlbumSortMode) = Unit
    override fun toggleView() = Unit
    override suspend fun refresh() = Unit
    override fun delete(album: Album) = Unit
  }

  @Composable
  private fun Albums(query: ListQuery) {
    val search = androidx.compose.runtime.remember { ListSearch() }.apply {
      follow(SearchedList.Albums)
      set(query)
    }
    Column {
      Row { host.actions?.invoke(this) }
      AlbumsScreen(albums, NoPictures, host, albumActions, search = search)
    }
  }

  @Test fun albums() = picture("albums-searched") { Albums(ListQuery("kyto")) }

  @Test fun albumsDark() = picture("albums-searched-dark", dark = true) { Albums(ListQuery("kyto")) }

  @Test fun albumsLargeText() = picture("albums-searched-font-150", fontScale = 1.5f) { Albums(ListQuery("kyto")) }

  @Test fun albumsNothing() = picture("albums-searched-none") { Albums(ListQuery("zzz")) }

  private val spaces = SpacesState(
    listOf(
      space("Family", SpaceRole.Owner, members = listOf(member("me", SpaceRole.Owner), member("ann", SpaceRole.Editor), member("ben", SpaceRole.Viewer))),
      space("Climbing", SpaceRole.Editor), space("Book club", SpaceRole.Viewer), space("Work", SpaceRole.Owner),
    ),
    SpaceSortMode.Name, context = context(), density = CardDensity.Small,
  )

  private val spaceActions = object : SpacesActions {
    override fun open(space: RemoteId) = Unit
    override fun sort(mode: SpaceSortMode) = Unit
    override suspend fun refresh() = Unit
    override fun create() = Unit
    override suspend fun edit(space: Space, name: String, description: String, color: String?): String? = null
    override fun delete(space: Space) = Unit
  }

  @Composable
  private fun Spaces() {
    val search = androidx.compose.runtime.remember { ListSearch() }.apply {
      follow(SearchedList.Spaces)
      set(ListQuery(tokens = listOf(ListToken("${id("ann")}", "Ann"))))
    }
    Column {
      Row { host.actions?.invoke(this) }
      SpacesScreen(spaces, NoPictures, host, spaceActions, search = search)
    }
  }

  @Test fun spaces() = picture("spaces-searched") { Spaces() }

  @Test fun spacesDark() = picture("spaces-searched-dark", dark = true) { Spaces() }

  @Test fun spacesLargeText() = picture("spaces-searched-font-150", fontScale = 1.5f) { Spaces() }
}
