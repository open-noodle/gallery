package de.opennoodle.gallery.feature.collections

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.collections.albums.AlbumModel
import de.opennoodle.gallery.feature.collections.albums.AlbumPage
import de.opennoodle.gallery.feature.collections.albums.AlbumsModel
import de.opennoodle.gallery.feature.collections.albums.AlbumsTab
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.spaces.SpaceModel
import de.opennoodle.gallery.feature.collections.spaces.SpacePage
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.OpeningLevel
import de.opennoodle.gallery.ui.timeline.SkeletonLevel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Opening an album or a space whose photos take a while (owner, 2026-12-06): its cover stands at once with the name and the count
 * its list had, over squares at the density the photos will come at, and counts its own photos once they came.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class PageLoadTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val collections = FakeCollections()
  private val timelines = FakeTimelines()
  private val settings = FakeSettings(AppSettings(photoGrid = PhotoGridSettings(tilesPerRow = 4, density = 1)))

  @Before fun start() = OpeningLevel.forget()

  @After fun end() = OpeningLevel.forget()

  @Test fun `a page opens at the density last settled on in any grid, or else the kept one, or else tiles per row`() {
    assertEquals(Levels.of(4), openingLevel(PhotoGridSettings(tilesPerRow = 4)))
    assertEquals("the kept one", 5, openingLevel(PhotoGridSettings(tilesPerRow = 4, density = 5)))
    OpeningLevel.settled(3)
    assertEquals("the one last settled on", 3, openingLevel(PhotoGridSettings(tilesPerRow = 4, density = 5)))
  }

  /** The app's grid, as plain boxes: it draws where the app's would. */
  private val grid = object : PhotoGrid by PlainGrid {
    override fun level() = openingLevel(settings.state.value.photoGrid)
  }

  @Test fun `a big album opened from the list stands at once with the list's count, over squares at the last density, then counts its own`() {
    val alps = album("Alps", photos = 64_000)
    collections.albumList.value = listOf(alps)
    collections.unread.value = setOf(alps.id)
    val loading = MutableStateFlow<TimelineState>(TimelineState.Loading)
    timelines.states[TimelineScope.Album(alps.id)] = loading
    // Photos was zoomed in since the density was kept.
    OpeningLevel.settled(4)
    var route by mutableStateOf<Route?>(null)
    val host = TabHost(Tab.Albums, DockFold(1f)) { route = it }.apply {
      room = ShellRoom(96.dp, 120.dp)
      isShown = true
    }
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val albums = remember { AlbumsModel(scope, collections, settings, MutableStateFlow(context()), syncDone()) {} }
        when (val now = route) {
          null -> AlbumsTab(host, albums, NoPictures)
          is Route.Album -> {
            val model = remember(now) { AlbumModel(scope, collections, FakeMutations(), timelines, MutableStateFlow(context()), now.id, known = albums.known(now.id, context().viewer)) }
            AlbumPage(model, collections, grid, NoPictures, CollectionHooks({})) { route = null }
          }
          else -> Unit
        }
      }
    }
    compose.onNodeWithTag("album:${alps.id}").performClick()
    compose.waitForIdle()
    // The page's own read of the album has not come yet, nor its photos.
    compose.onNodeWithTag("cover").assertIsDisplayed()
    compose.onNodeWithText("Alps").assertIsDisplayed()
    compose.onNodeWithText("64,000 items", substring = true).assertIsDisplayed()
    compose.onNodeWithTag("photos-loading").assertIsDisplayed().assert(SemanticsMatcher.expectValue(SkeletonLevel, 4))
    collections.showAlbum(details(alps, "me" to null))
    collections.unread.value = emptySet()
    loading.value = TimelineState.Ready(FakeTimelines.snapshot(2))
    compose.waitForIdle()
    compose.onAllNodesWithTag("photos-loading").assertCountEquals(0)
    compose.onNodeWithTag("tile:1").assertIsDisplayed()
    compose.onNodeWithText("2 items", substring = true).assertIsDisplayed()
  }

  @Test fun `a space stands at once with its list's count while its photos load, then counts its own`() {
    val family = space("Family", SpaceRole.Owner, photos = 900)
    timelines.states[TimelineScope.Space(family.id)] = MutableStateFlow(TimelineState.Loading)
    collections.unread.value = setOf(family.id)
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = remember { SpaceModel(scope, collections, timelines, MutableStateFlow(context()), syncDone(), family.id, known = family) }
        SpacePage(model, collections, grid, NoPictures, CollectionHooks({})) {}
      }
    }
    compose.waitForIdle()
    compose.onNodeWithTag("cover").assertIsDisplayed()
    compose.onNodeWithText("Family").assertIsDisplayed()
    compose.onNodeWithText("900", substring = true).assertIsDisplayed()
    compose.onNodeWithTag("photos-loading").assert(SemanticsMatcher.expectValue(SkeletonLevel, 1))
    collections.showSpace(family)
    collections.unread.value = emptySet()
    timelines.states.getValue(TimelineScope.Space(family.id)).value = TimelineState.Ready(FakeTimelines.snapshot(3))
    compose.waitForIdle()
    compose.onNodeWithText("3 photos", substring = true).assertIsDisplayed()
  }

  @Test fun `with nothing known of it, an album shows its squares under its header until its photos come`() {
    val alps = album("Alps", photos = 64_000)
    timelines.states[TimelineScope.Album(alps.id)] = MutableStateFlow(TimelineState.Loading)
    collections.unread.value = setOf(alps.id)
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = remember { AlbumModel(scope, collections, FakeMutations(), timelines, MutableStateFlow(context()), alps.id) }
        AlbumPage(model, collections, grid, NoPictures, CollectionHooks({})) {}
      }
    }
    compose.waitForIdle()
    compose.onAllNodesWithTag("cover").assertCountEquals(0)
    compose.onNodeWithTag("photos-loading").assert(SemanticsMatcher.expectValue(SkeletonLevel, 1))
  }
}
