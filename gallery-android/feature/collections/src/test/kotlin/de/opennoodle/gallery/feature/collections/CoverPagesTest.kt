package de.opennoodle.gallery.feature.collections

import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertSame
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.shell.PageDock
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.feature.collections.albums.AlbumModel
import de.opennoodle.gallery.feature.collections.albums.AlbumPage
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.spaces.SpaceModel
import de.opennoodle.gallery.feature.collections.spaces.SpacePage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.design.shell.Grouping
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Space and album pages open on their cover (`HeroHeader`, `SpacePage.swift`, `AlbumPage.swift`), and
 * their covers are changed from their menus.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class CoverPagesTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val collections = FakeCollections()
  private val mutations = FakeMutations()
  private val timelines = FakeTimelines()
  private val family = id("Family")
  private val alps = id("Alps")
  private val photo: AssetDetails = FakeTimelines.details(RowKey(0, 7), id("me"))

  /** Where the grid says how far it scrolled; the test moves it. */
  private var scroll: PageScroll? = null
  private var overview: OverviewState? = null
  private val opened = ArrayList<Route>()
  private var bottom: androidx.compose.ui.unit.Dp? = null
  private var top: androidx.compose.ui.unit.Dp? = null
  private val grid = object : PhotoGrid {
    @Composable
    override fun Photos(page: GridPage, header: @Composable () -> Unit) {
      scroll = page.scroll
      overview = page.overview
      bottom = page.bottom
      top = page.top
      PlainGrid.Photos(page, header)
    }
  }

  private fun covered(space: Space, cover: AssetDetails?, recent: List<AssetDetails> = space.recent) = Space(
    space.id, space.name, space.description, space.color, space.createdBy, cover, space.coverCropY, space.hasPeople, space.hasPets, space.lastActivityAt,
    space.createdAt, space.updatedAt, space.members, space.photos, space.albums, recent, space.role, space.showsInTimeline, space.newPhotos,
    space.lastContributor, space.management,
  )

  /** What the shell puts in a searched page's title: the search's count. */
  private val count: @Composable () -> Unit = {
    androidx.compose.material3.Text("3 matches", Modifier.testTag("search-count"))
  }

  private fun spacePage(
    role: SpaceRole = SpaceRole.Owner, cover: AssetDetails? = photo, dock: PageDock? = null, recent: List<AssetDetails> = emptyList(),
    pictures: CollectionPictures = NoPictures, searched: Boolean = false, canOpen: (Route) -> Boolean = { true },
    policy: MotionPolicy = MotionPolicy.Reduced,
  ) {
    collections.showSpace(covered(space("Family", role, description = "Our photos"), cover, recent))
    compose.setContent {
      Window {
        CompositionLocalProvider(LocalPageDock provides dock, de.opennoodle.gallery.ui.design.shell.LocalTitleSlot provides count.takeIf { searched }, LocalMotionPolicy provides policy) {
        val scope = rememberCoroutineScope()
        val model = remember { SpaceModel(scope, collections, timelines, MutableStateFlow(context()), syncDone(), family) }
        SpacePage(model, collections, grid, pictures, CollectionHooks({ opened += it }, canOpen = canOpen)) { }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun albumPage(role: AlbumRole = AlbumRole.Owner, searched: Boolean = false) {
    val owner = if (role == AlbumRole.Owner) "me" else "ann"
    val made = album("Alps", owner = owner, role = role, shared = true)
    val shown = Album(
      made.id, made.name, made.description, made.createdAt, made.updatedAt, photo, made.isActivityEnabled, AlbumOrder.NewestFirst, made.photos, made.firstAt,
      made.lastAt, made.owner, made.role, made.isShared,
    )
    collections.showAlbum(details(shown, owner to AlbumRole.Owner, "me" to role))
    compose.setContent {
      Window {
        val scope = rememberCoroutineScope()
        val model = remember { AlbumModel(scope, collections, mutations, timelines, MutableStateFlow(context()), alps) }
        CompositionLocalProvider(de.opennoodle.gallery.ui.design.shell.LocalTitleSlot provides count.takeIf { searched }) {
          AlbumPage(model, collections, grid, NoPictures, CollectionHooks({})) { }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun title() = compose.onNodeWithTag("page-title", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()

  private fun scrollTo(y: Float, time: String? = null) {
    compose.runOnIdle {
      scroll!!.y = y
      scroll!!.time = time
    }
    compose.waitForIdle()
  }

  @Test
  fun `a space opens on its cover, its words over it, and the bar says nothing until the cover has scrolled by`() {
    // Given a space with a cover, when its page opens.
    spacePage()
    // Then the photo is at the top, edge to edge, the name and the rest on it, and the bar keeps only its buttons.
    compose.onNodeWithTag("cover").assertIsDisplayed()
    compose.onNodeWithTag("cover-photo").assertExists()
    compose.onNodeWithTag("space-header").assertIsDisplayed()
    compose.onNodeWithText("Our photos").assertIsDisplayed()
    val cover = compose.onNodeWithTag("cover").fetchSemanticsNode()
    assertEquals(0f, cover.positionInRoot.y, .5f)
    assertEquals(compose.onNodeWithTag("window").fetchSemanticsNode().size.width, cover.size.width)
    assertEquals("", title())
    compose.onNodeWithTag("back").assertIsDisplayed()
    compose.onNodeWithTag("space-menu").assertIsDisplayed()
    // When the photos scroll a little, the cover goes up with them and its photo less (parallax).
    scrollTo(100f)
    val moved = compose.onNodeWithTag("cover").fetchSemanticsNode().positionInRoot.y
    val photoAt = compose.onNodeWithTag("cover-photo", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
    assertEquals(-100f, moved, .5f)
    assertEquals(100f * PARALLAX, photoAt - moved, .5f)
    assertEquals("", title())
    // When it has scrolled by, the bar says the name and the time on screen.
    scrollTo(5000f, "May 2024")
    assertEquals("Family", title())
    compose.onNodeWithTag("page-subtitle", useUnmergedTree = true).assertTextEquals("May 2024")
    // And back at the top it is empty again.
    scrollTo(0f, "May 2024")
    assertEquals("", title())
    compose.onAllNodesWithTag("page-subtitle", useUnmergedTree = true).assertCountEquals(0)
  }

  /** The people are on the bar or in the menu, one of the two and never both. */
  private fun peopleAre(onBar: Boolean) {
    compose.onAllNodesWithTag("space-view-people").assertCountEquals(if (onBar) 1 else 0)
    compose.onNodeWithTag("space-menu").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("menu-members").assertIsDisplayed()
    compose.onAllNodesWithTag("menu-people").assertCountEquals(if (onBar) 0 else 1)
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  private fun peopleOpenFrom(tag: String) {
    opened.clear()
    compose.onNodeWithTag(tag).performClick()
    compose.waitForIdle()
    assertEquals(listOf<Route>(Route.SpacePeople(family)), opened)
  }

  @Test
  fun `past its cover a space's people are in the menu, and nowhere twice`() {
    // On the cover: the bar's button.
    spacePage()
    peopleAre(onBar = true)
    peopleOpenFrom("space-view-people")
    // Past it: the menu's entry, which opens the same page.
    scrollTo(5000f, "May 2024")
    peopleAre(onBar = false)
    compose.onNodeWithTag("space-menu").performClick()
    peopleOpenFrom("menu-people")
    // Back at the top: the button again.
    scrollTo(0f)
    peopleAre(onBar = true)
  }

  @Test
  fun `while a space is searched its people are in the menu`() {
    spacePage(searched = true)
    peopleAre(onBar = false)
  }

  @Test
  fun `where a space has no people page, neither the bar nor the menu offers it`() {
    spacePage(canOpen = { it !is Route.SpacePeople })
    for (y in listOf(0f, 5000f)) {
      scrollTo(y)
      compose.onAllNodesWithTag("space-view-people").assertCountEquals(0)
      compose.onNodeWithTag("space-menu").performClick()
      compose.waitForIdle()
      compose.onAllNodesWithTag("menu-people").assertCountEquals(0)
      compose.onNodeWithTag("menu-members").performClick()
      compose.waitForIdle()
    }
  }

  @Test
  fun `the way to a space's people is there while its cover is, and leaves its room to the name`() {
    // Given a space on its cover, when it scrolls a little, then its people are still on the bar, before what stays there.
    spacePage()
    scrollTo(100f)
    val people = compose.onNodeWithTag("space-view-people").assertIsDisplayed().fetchSemanticsNode().positionInRoot.x
    val add = compose.onNodeWithTag("space-add").fetchSemanticsNode().positionInRoot.x
    assertTrue(people < add)
    // When the cover has scrolled by, the name is there instead, and the other buttons have not moved.
    scrollTo(5000f, "May 2024")
    assertEquals("Family", title())
    compose.onAllNodesWithTag("space-view-people").assertCountEquals(0)
    assertEquals(add, compose.onNodeWithTag("space-add").assertIsDisplayed().fetchSemanticsNode().positionInRoot.x, .5f)
    compose.onNodeWithTag("space-menu").assertIsDisplayed()
    // And back at the top they are there again.
    scrollTo(0f)
    compose.onNodeWithTag("space-view-people").assertIsDisplayed()
    // The same with the years.
    compose.runOnIdle { overview!!.choose(Grouping.Years) }
    compose.waitForIdle()
    compose.onNodeWithTag("space-view-people").assertIsDisplayed()
    compose.runOnIdle { overview!!.yearsOffset = 5000f }
    compose.waitForIdle()
    compose.onAllNodesWithTag("space-view-people").assertCountEquals(0)
  }

  private fun left(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x

  private fun isOnBar() = compose.onAllNodesWithTag("space-view-people").fetchSemanticsNodes().isNotEmpty()

  private fun nameRoom() = compose.onNodeWithTag("page-title", useUnmergedTree = true).fetchSemanticsNode().size.width

  /** What the bar looks like in every frame after a scroll, for as long as anything on it could move. */
  private fun <T> framesAfter(y: Float, read: () -> T): List<T> {
    compose.mainClock.autoAdvance = false
    compose.runOnUiThread { scroll!!.y = y }
    val frames = List(40) { compose.mainClock.advanceTimeByFrame(); read() }
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    return frames
  }

  @Test
  fun `a space's people leave the bar and come back gradually, and no other button moves`() {
    // Given a space on its cover, for somebody who has not asked for less motion.
    spacePage(policy = MotionPolicy.Full)
    val (people, add, menu) = listOf("space-view-people", "space-add", "space-menu").map(::left)
    val narrow = nameRoom()
    for (y in listOf(5000f, 0f)) {
      // When the cover scrolls by, or comes back.
      val frames = framesAfter(y) {
        assertEquals(add, left("space-add"), .5f)
        assertEquals(menu, left("space-menu"), .5f)
        // Where it stands, it fades: it does not slide under its neighbours.
        if (isOnBar()) assertEquals(people, left("space-view-people"), 1f)
        isOnBar() to nameRoom()
      }
      // Then the name's room grows or shrinks over several frames, one way only.
      val rooms = frames.map { it.second }
      assertTrue("several steps: $rooms", rooms.distinct().size >= 5)
      assertEquals(if (y == 0f) rooms.sortedDescending() else rooms.sorted(), rooms)
      if (y == 0f) assertEquals(narrow, rooms.last()) else assertTrue(rooms.last() > narrow + 40)
      // And the button goes once, or comes once.
      assertEquals(1, frames.map { it.first }.let { shown -> (listOf(y != 0f) + shown).zipWithNext().count { (a, b) -> a != b } })
    }
  }

  @Test
  fun `with less motion a space's people give their room to the name at once`() {
    spacePage(policy = MotionPolicy.Reduced)
    val narrow = nameRoom()
    val rooms = framesAfter(5000f, ::nameRoom)
    // The room jumps, and the last step is the gap beside a button that has faded away.
    assertTrue("no movement: $rooms", rooms.distinct().size <= 3)
    assertTrue(rooms[3] > narrow + 40)
  }

  @Test
  fun `a finger resting where the cover ends does not make the people blink`() {
    // Given a space scrolled just as far as its people leave the bar.
    spacePage()
    val edge = (0..400).first { y -> scrollTo(y.toFloat()); !isOnBar() }.toFloat()
    // When the photos go a little back and forth there, then the button stays away.
    for (y in listOf(edge - 6, edge + 6, edge - 12, edge, edge - 20)) {
      scrollTo(y)
      assertTrue("at $y of $edge", !isOnBar())
    }
    // Until the cover is clearly back; and then it takes the whole way to go again.
    for (y in listOf(edge - 30, edge - 12, edge - 1)) {
      scrollTo(y)
      assertTrue("at $y of $edge", isOnBar())
    }
    scrollTo(edge)
    assertTrue(!isOnBar())
  }

  @Test
  fun `in Years and Months the cover goes up with the cards as it does with the photos`() {
    // Given a space on its cover, in Months.
    spacePage()
    compose.runOnIdle { overview!!.choose(Grouping.Months) }
    compose.waitForIdle()
    assertEquals(0f, compose.onNodeWithTag("cover").fetchSemanticsNode().positionInRoot.y, .5f)
    // When the months scroll, the cover goes with them.
    compose.runOnIdle { overview!!.monthsOffset = 120f }
    compose.waitForIdle()
    assertEquals(-120f, compose.onNodeWithTag("cover").fetchSemanticsNode().positionInRoot.y, .5f)
    // And in Years it follows the years, which have not moved.
    compose.runOnIdle { overview!!.choose(Grouping.Years) }
    compose.waitForIdle()
    assertEquals(0f, compose.onNodeWithTag("cover").fetchSemanticsNode().positionInRoot.y, .5f)
    // Scrolled by, the bar says the name.
    compose.runOnIdle { overview!!.yearsOffset = 5000f }
    compose.waitForIdle()
    assertEquals("Family", title())
  }

  @Test
  fun `under the dock a space's Years, Months and All are the dock's, and its photos end above it`() {
    val dock = PageDock().apply {
      tabs = 120.dp
      row = 56.dp
    }
    spacePage(dock = dock)
    assertTrue(dock.wanted)
    compose.onAllNodesWithTag("grouping").assertCountEquals(0)
    compose.runOnIdle { assertSame(overview, dock.grouping) }
    assertEquals(176.dp, bottom)
    // Where there is no dock, as on a phone lying down, the page has its own row again.
    compose.runOnIdle { dock.tabs = 0.dp }
    compose.waitForIdle()
    compose.onNodeWithTag("grouping").assertIsDisplayed()
  }

  /** The room of a grid that a finger threw stays what it was while the keyboard of a search goes: changed, the photos would stop. */
  @Test
  fun `the keyboard of a search takes no room from the photos, over the dock and without one`() {
    val dock = PageDock().apply {
      tabs = 120.dp
      row = 56.dp
    }
    spacePage(dock = dock, searched = true)
    for ((tabs, room) in listOf(120.dp to 176.dp, 0.dp to 0.dp)) {
      compose.runOnIdle { dock.tabs = tabs }
      for (height in listOf(330, 200, 0)) {
        keyboard(height)
        assertEquals("keyboard $height, dock $tabs", room, bottom)
      }
    }
  }

  private fun keyboard(height: Int) {
    compose.runOnIdle {
      val insets = android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, height)).build()
      compose.activity.window.decorView.dispatchApplyWindowInsets(insets)
    }
    compose.waitForIdle()
  }

  @Test
  fun `a space without a cover shows its colour`() {
    spacePage(cover = null)
    compose.onNodeWithTag("cover-ground").assertExists()
    compose.onAllNodesWithTag("cover-photo").assertCountEquals(0)
  }

  @Test
  fun `a space without a chosen cover opens on its newest photo, as its card shows it`() {
    // Given a space whose owner chose no cover, with recent photos as the Spaces list has them.
    val newest = FakeTimelines.details(RowKey(0, 9), id("me"))
    val asked = java.util.concurrent.CopyOnWriteArrayList<RemoteId>()
    val recording = object : CollectionPictures by NoPictures {
      override suspend fun photo(asset: RemoteId, side: Int): androidx.compose.ui.graphics.ImageBitmap? = null.also { asked += asset }
    }
    // When its page opens.
    spacePage(cover = null, recent = listOf(newest, photo), pictures = recording)
    // Then the cover is the newest of them, not the space's colour.
    compose.onNodeWithTag("cover-photo").assertExists()
    compose.onAllNodesWithTag("cover-ground").assertCountEquals(0)
    compose.waitForIdle()
    assertTrue(asked.toString(), newest.ref.remote!! in asked)
  }

  @Test
  fun `its owners and editors choose a cover among its photos from the menu`() {
    // Given an editor.
    spacePage(SpaceRole.Editor)
    // When they choose Change cover and tap a photo.
    compose.onNodeWithTag("space-menu").performClick()
    compose.onNodeWithTag("menu-cover").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("cover-picker").assertIsDisplayed()
    compose.onNodeWithTag("tile:1").performClick()
    compose.waitForIdle()
    // Then that photo is asked to be the cover, the page is back, and it says so.
    assertEquals(CollectionChange.EditSpace(family, cover = RemoteId(1, 2)), collections.changes.last())
    compose.onAllNodesWithTag("cover-picker").assertCountEquals(0)
    compose.onNodeWithText("Space cover updated").assertIsDisplayed()
  }

  @Test
  fun `back leaves the cover as it was`() {
    spacePage()
    compose.onNodeWithTag("space-menu").performClick()
    compose.onNodeWithTag("menu-cover").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("back").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("cover-picker").assertCountEquals(0)
    assertTrue(collections.changes.none { it is CollectionChange.EditSpace })
  }

  @Test
  fun `an album opens on its cover, and its owner changes it from the menu`() {
    albumPage()
    compose.onNodeWithTag("cover").assertIsDisplayed()
    compose.onNodeWithTag("album-header").assertIsDisplayed()
    assertEquals("", title())
    compose.onNodeWithTag("album-menu").performClick()
    compose.onNodeWithTag("menu-cover").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("tile:0").performClick()
    compose.waitForIdle()
    assertEquals(listOf<Mutation>(Mutation.SetAlbumCover(alps, RemoteId(1, 1))), mutations.asked)
    compose.onNodeWithText("Album cover updated").assertIsDisplayed()
  }

  @Test
  fun `a member of an album who does not own it is not offered its cover`() {
    albumPage(AlbumRole.Editor)
    compose.onNodeWithTag("album-menu").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("menu-cover").assertCountEquals(0)
  }

  @Test
  fun `the shade under the words is the cover's own colour, dark enough for white`() {
    val red = shadeOf(androidx.compose.ui.graphics.Color(.9f, .1f, .1f))
    assertTrue(red.red > red.green && abs(red.red - .2f) < .01f)
    assertEquals(androidx.compose.ui.graphics.Color(.1f, .1f, .1f), shadeOf(androidx.compose.ui.graphics.Color(.1f, .1f, .1f)))
    assertEquals(shadeOf(null), coverShade(null))
  }

  /**
   * Given a space searched (the shell puts the search's count in its title), then its cover, its words (name, photos and members)
   * and its albums row give way: the results start under the bar, and the count is said once, in the title. Not searched, they stand.
   */
  @Test
  fun `a searched space gives its cover, words and albums row way to the results`() {
    spacePage(searched = true)
    compose.onAllNodesWithTag("cover").assertCountEquals(0)
    compose.onAllNodesWithTag("space-header").assertCountEquals(0)
    compose.onAllNodesWithTag("albums-shelf").assertCountEquals(0)
    compose.onAllNodesWithTag("space-view-people").assertCountEquals(0)
    compose.onNodeWithTag("search-count").assertIsDisplayed()
    // Under the bar and the Years, Months and All row, not under a cover 320 high.
    assertTrue("the results start under the bar: $top", top!! < COVER)
  }

  /** The same for an album: its cover and its words give way while it is searched. */
  @Test
  fun `a searched album gives its cover and words way to the results`() {
    albumPage(searched = true)
    compose.onAllNodesWithTag("cover").assertCountEquals(0)
    compose.onAllNodesWithTag("album-header").assertCountEquals(0)
    compose.onNodeWithTag("search-count").assertIsDisplayed()
  }
}
