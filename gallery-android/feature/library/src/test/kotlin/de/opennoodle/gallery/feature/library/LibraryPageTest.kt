package de.opennoodle.gallery.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.height
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.Partner
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabTap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `library_page_test.dart`, `library_collection_order_test.dart`, and the shelves with a pinned row. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class LibraryPageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val gallery = Capabilities(setOf(Capability.SharedSpaces, Capability.Trash), loaded = true)
  private val settings = FakeSettings()
  private val timelines = FakeTimelines()
  private val facts = MutableStateFlow(LibraryFacts(gallery, isOnline = true, trashDays = 30))
  private val camera = DeviceAlbum(DeviceAlbumId("external_primary", "cam"), "Camera", true, 12, null, null, AlbumSelection.None, true)
  private val screenshots = DeviceAlbum(DeviceAlbumId("external_primary", "shots"), "Screenshots", false, 3, null, null, AlbumSelection.None, true)
  private val empty = DeviceAlbum(DeviceAlbumId("external_primary", "empty"), "Empty", false, 0, null, null, AlbumSelection.Selected, true)
  private val albums = MutableStateFlow<List<DeviceAlbum>?>(listOf(screenshots, empty, camera))
  private val partners = MutableStateFlow(Partners(emptyList(), listOf(Partner(CollectionUser(id("zoe"), "Zoe", "zoe@example.org", "primary", false, 0), true))))
  private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
  private val model = LibraryModel(scope, timelines, settings, facts, albums, partners)
  private val pictures = DrawnPictures()
  private val opened = ArrayList<Route>()
  private val host = TabHost(Tab.Library, DockFold(1f)) { opened += it }.apply {
    room = ShellRoom(96.dp, 120.dp)
    isShown = true
    policy = Policy()
    tabs = listOf(Tab.Photos, Tab.Spaces, Tab.Library)
  }
  private val taps = ArrayList<TabTap>()
  private val slot = { name: String ->
    LibraryShelf { scope ->
      LaunchedEffect(scope) { scope.taps.collect { taps += it } }
      Text(name, Modifier.testTag("shelf:$name").height(200.dp))
    }
  }
  private var slots = LibrarySlots(albums = slot("albums"), spaces = slot("spaces"), people = slot("people"), rows = listOf(listRows(model, PhotoList.Archive), listRows(model, PhotoList.Trash), deviceRow(model)))

  /** Until there is content, an idle wait finds no root to wait for and takes two seconds of real time for nothing. */
  private var shown = false

  private fun show(size: DpSize = Phone) {
    shown = true
    compose.setContent {
      Window(size) {
        scheme = androidx.compose.material3.MaterialTheme.colorScheme
        LibraryPage(host, model, pictures, slots)
      }
    }
    compose.waitForIdle()
  }

  private lateinit var scheme: androidx.compose.material3.ColorScheme

  private fun photos(list: PhotoList, count: Int) = if (shown) compose.runOnIdle { timelines.open(list.scope, count) } else timelines.open(list.scope, count)

  private fun everything() {
    for (list in PhotoList.entries) photos(list, 3)
    if (shown) compose.waitForIdle()
  }

  private fun scrollTo(tag: String) = compose.onNodeWithTag("library").performScrollToNode(hasTestTag(tag))

  // ---- pinned row

  @Test
  fun `before anything was pinned, Favorites is, and opens its page`() {
    everything()
    show()
    compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Favorites)}").assertIsDisplayed().performClick()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.Favorites)), opened)
  }

  @Test
  fun `the add sheet offers what is not pinned yet, and a choice goes to the end, stored`() {
    everything()
    show()
    compose.onNodeWithTag("add-pin").performClick()
    compose.onNodeWithTag("candidate:${Route.Photos(PhotoList.Favorites)}").assertDoesNotExist()
    compose.onNodeWithText("Zoe's photos", substring = true).assertExists()
    compose.onNodeWithTag("candidate:${Route.DeviceAlbum("external_primary", "cam")}").assertExists()
    compose.onNodeWithTag("candidate:${Route.DeviceAlbum("external_primary", "empty")}").assertDoesNotExist()
    compose.onNodeWithTag("candidate:${Route.Photos(PhotoList.Trash)}").performClick()
    compose.waitForIdle()
    assertEquals(listOf(Route.Photos(PhotoList.Favorites), Route.Photos(PhotoList.Trash)), Pins.read(settings.state.value.libraryPins))
    compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Trash)}").assertIsDisplayed()
  }

  private fun inSheet(text: String) =
    compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(hasTestTag("add-pin-sheet")) and androidx.compose.ui.test.hasText(text), useUnmergedTree = true)

  @Test
  fun `the add sheet searches by name, in sections by kind, each with its cover`() {
    everything()
    show()
    compose.onNodeWithTag("add-pin").performClick()
    inSheet("Collections").assertCountEquals(1)
    inSheet("Partners").assertCountEquals(1)
    inSheet("On this device").assertCountEquals(1)
    compose.onNodeWithTag("candidate-cover:${Route.Photos(PhotoList.Trash)}", useUnmergedTree = true).assertExists()
    compose.onNodeWithTag("candidate-cover:${Route.DeviceAlbum("external_primary", "cam")}", useUnmergedTree = true).assertExists()
    compose.onNodeWithTag("pin-query").performTextInput("cam")
    compose.onNodeWithTag("candidate:${Route.DeviceAlbum("external_primary", "cam")}").assertExists()
    compose.onNodeWithTag("candidate:${Route.Photos(PhotoList.Trash)}").assertDoesNotExist()
    inSheet("Collections").assertCountEquals(0)
    compose.onNodeWithTag("pin-query").performTextReplacement("zzz")
    compose.onNodeWithTag("pin-none").assertExists()
  }

  @Test
  fun `what one account pinned is neither shown to the next one nor built on`() {
    val owner = MutableStateFlow<String?>("alice")
    val model = LibraryModel(scope, timelines, settings, facts, albums, partners, owner)
    model.pin(Route.Partner(id("zoe")))
    val alices = model.pins.value
    assertTrue(Route.Partner(id("zoe")) in alices)
    owner.value = "bob"
    assertEquals(Pins.read(null), model.pins.value)
    // Nor built on: what bob pins starts from the default.
    model.pin(Route.Photos(PhotoList.Trash))
    assertEquals(Pins.add(Pins.read(null), Route.Photos(PhotoList.Trash)), model.pins.value)
    owner.value = null
    assertEquals(Pins.read(null), model.pins.value)
  }

  @Test
  fun `a long press moves a pin or takes it away`() {
    everything()
    settings.change { it.copy(libraryPins = Pins.write(listOf(Route.Photos(PhotoList.Favorites), Route.Photos(PhotoList.Videos)))) }
    show()
    compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Favorites)}").performTouchInput { longClick() }
    compose.onNodeWithTag("pin-earlier").assertDoesNotExist()
    compose.onNodeWithTag("pin-later").performClick()
    compose.waitForIdle()
    assertEquals(listOf(Route.Photos(PhotoList.Videos), Route.Photos(PhotoList.Favorites)), Pins.read(settings.state.value.libraryPins))
    // Taking a pin away is red.
    val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
    compose.onNode(androidx.compose.ui.test.hasAnyAncestor(hasTestTag("unpin")) and androidx.compose.ui.test.hasText("Unpin"), useUnmergedTree = true).fetchSemanticsNode()
      .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(results)
    assertEquals(scheme.error, results.single().layoutInput.style.color)
    compose.onNodeWithTag("unpin").performClick()
    compose.waitForIdle()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.Videos)), Pins.read(settings.state.value.libraryPins))
    compose.onNodeWithTag("pin-sheet").assertDoesNotExist()
  }

  @Test
  fun `TalkBack moves and takes away by actions, and a pin says its name`() {
    everything()
    settings.change { it.copy(libraryPins = Pins.write(listOf(Route.Photos(PhotoList.Favorites), Route.Photos(PhotoList.Videos)))) }
    show()
    val videos = compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Videos)}")
    videos.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Videos")))
    val actions = videos.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
    assertEquals(listOf("Move earlier", "Unpin"), actions)
    compose.runOnIdle { videos.fetchSemanticsNode().config[SemanticsActions.CustomActions].first().action() }
    compose.waitForIdle()
    assertEquals(listOf(Route.Photos(PhotoList.Videos), Route.Photos(PhotoList.Favorites)), Pins.read(settings.state.value.libraryPins))
  }

  @Test
  fun `a pin of something gone is not shown and keeps its place, the trash of a server without one too`() {
    everything()
    val gone = Route.Partner(id("gone"))
    val pins = listOf(Route.Photos(PhotoList.Favorites), gone, Route.Photos(PhotoList.Trash), Route.Partner(id("zoe")))
    settings.change { it.copy(libraryPins = Pins.write(pins)) }
    facts.value = LibraryFacts(Capabilities(setOf(Capability.SharedSpaces), loaded = true))
    show()
    compose.onNodeWithTag("pin:$gone").assertDoesNotExist()
    compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Trash)}").assertDoesNotExist()
    compose.onNodeWithTag("pin:${Route.Partner(id("zoe"))}").assertIsDisplayed()
    compose.onNodeWithTag("pin:${Route.Partner(id("zoe"))}").performTouchInput { longClick() }
    compose.onNodeWithTag("pin-earlier").performClick()
    compose.waitForIdle()
    assertEquals("moved past the hidden ones to the one shown before it", listOf(Route.Partner(id("zoe")), Route.Photos(PhotoList.Favorites), gone, Route.Photos(PhotoList.Trash)), Pins.read(settings.state.value.libraryPins))
  }

  @Test
  fun `an open sheet comes back after the process ended`() {
    everything()
    val restore = StateRestorationTester(compose)
    restore.setContent { Window { LibraryPage(host, model, pictures, slots) } }
    compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Favorites)}").performTouchInput { longClick() }
    compose.onNodeWithTag("unpin").assertExists()
    restore.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("unpin").assertExists()
  }

  // ---- shelves

  @Test
  fun `the shelf of Albums leads where Spaces is in the dock, Spaces where Albums is, neither on a tablet`() {
    everything()
    show()
    compose.onNodeWithTag("shelf:albums").assertExists()
    compose.onNodeWithTag("shelf:spaces").assertDoesNotExist()
    compose.runOnIdle { host.tabs = listOf(Tab.Photos, Tab.Albums, Tab.Library) }
    compose.onNodeWithTag("shelf:spaces").assertExists()
    compose.onNodeWithTag("shelf:albums").assertDoesNotExist()
    compose.runOnIdle { host.tabs = listOf(Tab.Photos, Tab.Albums, Tab.Spaces, Tab.Library) }
    compose.onNodeWithTag("shelf:spaces").assertDoesNotExist()
    compose.onNodeWithTag("shelf:albums").assertDoesNotExist()
    compose.onNodeWithTag("shelf:people").assertExists()
  }

  @Test
  fun `a shelf not built yet is not there`() {
    everything()
    slots = LibrarySlots(rows = slots.rows)
    show()
    compose.onNodeWithTag("quick:Favorites").assertExists()
    compose.onNodeWithTag("shelf:albums").assertDoesNotExist()
    compose.onNodeWithTag("shelf:people").assertDoesNotExist()
  }

  /**
   * Given the lists not read yet, then each of Favorites, Videos and Recently added is a block of its size; once read, each is its tile
   * saying how many, an empty one too (#1425: three sections, none leaves a blank place).
   */
  @Test
  fun `quick tiles are blocks while unknown, then each says how many`() {
    show()
    compose.onNodeWithTag("quick:Favorites").assertDoesNotExist()
    compose.onNodeWithTag("quick-block:Favorites").assertExists()
    photos(PhotoList.Favorites, 3)
    photos(PhotoList.Videos, 0)
    photos(PhotoList.RecentlyAdded, 1200)
    compose.onNodeWithTag("quick:Favorites").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Favorites, 3 items")))
    compose.onNodeWithTag("quick:Videos").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Videos, 0 items")))
    compose.onNodeWithTag("quick:RecentlyAdded").performClick()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.RecentlyAdded)), opened)
  }

  /** Given a phone, then the three lists are tiles of one cell (64 high) of four columns, 14 in from the sides, side by side. */
  @Test
  fun `quick tiles are one cell of the grid and show their count`() = quickTiles(Phone, columns = 4)

  /** Given a wider window, then the grid has more columns (eight at 900), and a tile is still one cell. */
  @Test
  fun `quick tiles are one cell in a wide window`() = quickTiles(DpSize(900.dp, 1200.dp), columns = 8)

  private fun quickTiles(size: DpSize, columns: Int) {
    show(size)
    photos(PhotoList.Favorites, 3)
    photos(PhotoList.Videos, 0)
    photos(PhotoList.RecentlyAdded, 1200)
    compose.waitForIdle()
    val favorites = compose.onNodeWithTag("quick:Favorites").getBoundsInRoot()
    val videos = compose.onNodeWithTag("quick:Videos").getBoundsInRoot()
    val width = (size.width - 28.dp - 8.dp * (columns - 1)) / columns
    assertEquals(64f, (favorites.bottom - favorites.top).value, .5f)
    assertEquals(width.value, (favorites.right - favorites.left).value, .5f)
    assertEquals(14f, favorites.left.value, .5f)
    assertEquals((favorites.right + 8.dp).value, videos.left.value, .5f)
    assertEquals(favorites.top.value, videos.top.value, .5f)
    compose.onNodeWithTag("quick-count:RecentlyAdded", useUnmergedTree = true).assertTextEquals("1,200")
    compose.onNodeWithTag("quick-count:Favorites", useUnmergedTree = true).assertTextEquals("3")
  }

  /** Given no photos in any of the three lists, then each is still its tile, saying none: a section of the page leaves no blank place. */
  @Test
  fun `no photos in any of them, and each is still a tile`() {
    for (list in quickLists) photos(list, 0)
    show()
    for (list in quickLists) compose.onNodeWithTag("quick:${list.name}").assertExists()
  }

  /**
   * Given nothing stored (the untouched page), then it draws today's order: the Pinned row, the lead shelf, the three lists in one row
   * a lead (20) below it, People, then the quiet rows.
   */
  @Test
  fun `the untouched page draws today's order`() {
    everything()
    show()
    fun top(tag: String) = compose.onNodeWithTag(tag).getBoundsInRoot().top.value
    val order = listOf("pinned", "shelf:albums", "quick:Favorites", "shelf:people").map(::top)
    assertEquals(order.sorted(), order)
    assertEquals(top("quick:Favorites"), top("quick:RecentlyAdded"), .5f)
    assertEquals(compose.onNodeWithTag("shelf:albums").getBoundsInRoot().bottom.value + 20f, top("quick:Favorites"), .5f)
  }

  /** Given a stored layout that hid People and touched Spaces, then People is not drawn, and Spaces is although the bar leads with Albums. */
  @Test
  fun `a stored layout decides what is drawn`() {
    everything()
    val c = model.layoutContext(host.tabs, null)
    val spaces = CollectionsWidgetId.Section(CollectionsSection.Spaces)
    val layout = model.layout.value.hide(CollectionsWidgetId.Section(CollectionsSection.People), c).hide(spaces, c).restore(spaces, c)
    model.setLayout(layout)
    show()
    compose.onNodeWithTag("shelf:people").assertDoesNotExist()
    compose.onNodeWithTag("shelf:spaces").assertExists()
    compose.onNodeWithTag("shelf:albums").assertExists()
  }

  /**
   * Given pins that all have a widget of their own on the page, then the Pinned row is not drawn; given pins none of which can be shown
   * (their pages gone), then the row stays, with its "+" (iOS `PinnedRow`'s rule).
   */
  @Test
  fun `the Pinned row goes once every pin is on the page, and stays while none can be shown`() {
    everything()
    val favorites = Pins.write(listOf(Route.Photos(PhotoList.Favorites))).single()
    model.setLayout(model.layout.value.place(favorites, 1, model.layoutContext(host.tabs, null)))
    show()
    compose.onNodeWithTag("add-pin").assertDoesNotExist()
    compose.onNodeWithTag("collections-pin:$favorites").assertExists()
    compose.runOnIdle { model.setLayout(CollectionsLayout.defaults) }
    compose.runOnIdle { settings.change { it.copy(libraryPins = Pins.write(listOf(Route.Album(id("gone"))))) } }
    compose.onNodeWithTag("add-pin").assertExists()
  }

  @Test
  fun `the trash is a row only where the server keeps one, and rows say how many`() {
    everything()
    photos(PhotoList.Archive, 1234)
    show()
    scrollTo("quiet")
    compose.onNodeWithTag("library:Trash").assertExists()
    compose.onNodeWithText("1,234").assertExists()
    compose.onNodeWithTag("library:device").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role))
    compose.onNodeWithText("2", useUnmergedTree = true).assertExists()
    facts.value = LibraryFacts(Capabilities(setOf(Capability.SharedSpaces), loaded = true))
    compose.waitForIdle()
    compose.onNodeWithTag("library:Trash").assertDoesNotExist()
    compose.onNodeWithTag("library:Archive").performClick()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.Archive)), opened)
  }

  // Given the trash and the archive in the bar, when Collections is shown, then their rows are not; out of it, they are.
  @Test
  fun `a page that is a place of the bar has no row`() {
    everything()
    host.tabs = listOf(Tab.Photos, Tab.Trash, Tab.Archive, Tab.Library)
    show()
    scrollTo("quiet")
    compose.onNodeWithTag("library:device").assertExists()
    compose.onNodeWithTag("library:Trash").assertDoesNotExist()
    compose.onNodeWithTag("library:Archive").assertDoesNotExist()
    compose.runOnIdle { host.tabs = listOf(Tab.Photos, Tab.Library) }
    compose.waitForIdle()
    compose.onNodeWithTag("library:Trash").assertExists()
    compose.onNodeWithTag("library:Archive").assertExists()
  }

  @Test
  fun `offline, what needs the server is faded and opens nothing, the rest opens`() {
    everything()
    facts.value = LibraryFacts(gallery, isOnline = false)
    val server = LibraryRows { listOf(LibraryRow("library:folders", Route.SharedLinks, "Folders", needsServer = true) { }) }
    slots = LibrarySlots(rows = slots.rows + server)
    show()
    scrollTo("library:folders")
    compose.onNodeWithTag("library:folders").assertIsNotEnabled()
    compose.onNodeWithTag("library:Archive").performClick()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.Archive)), opened)
  }

  @Test
  fun `a tap on the tab reaches the shelves, again scrolls to the top`() {
    everything()
    val tall = LibraryShelf { scope ->
      LaunchedEffect(scope) { scope.taps.collect { taps += it } }
      Text("people", Modifier.testTag("shelf:people").height(1200.dp))
    }
    slots = LibrarySlots(people = tall, rows = slots.rows)
    show()
    scrollTo("bottom")
    compose.onNodeWithTag("pinned").assertIsNotDisplayed()
    compose.runOnIdle { host.tap(TabTap(again = true)) }
    compose.waitForIdle()
    compose.onNodeWithTag("pinned").assertIsDisplayed()
    assertTrue(taps.isNotEmpty())
  }

  @Test
  fun `the albums shelf shows the albums and opens one, and is not there without any`() {
    everything()
    val list = MutableStateFlow<List<Album>>(emptyList())
    slots = LibrarySlots(albums = albumsShelf(list, pictures), rows = slots.rows)
    show()
    compose.onNodeWithTag("albums-shelf").assertDoesNotExist()
    list.value = listOf(
      Album(id("trip"), "Trip", "", 0, 0, details(RowKey(0, 9)), false, AlbumOrder.NewestFirst, 12, null, null, null, null, false),
    )
    compose.onNodeWithTag("album:${id("trip")}").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Trip, 12 items")))
      .performClick()
    assertEquals(listOf<Route>(Route.Album(id("trip"))), opened)
  }

  @Test
  fun `an album can be pinned from the sheet, and shows in the row by its name`() {
    everything()
    val list = MutableStateFlow(listOf(Album(id("trip"), "Trip", "", 0, 0, details(RowKey(0, 9)), false, AlbumOrder.NewestFirst, 12, null, null, null, null, false)))
    slots = LibrarySlots(rows = slots.rows, pins = listOf(collectionPins(list, MutableStateFlow(emptyList()))))
    show()
    compose.onNodeWithTag("add-pin").performClick()
    compose.onNodeWithTag("candidate:${Route.Album(id("trip"))}").performClick()
    compose.waitForIdle()
    assertTrue(Route.Album(id("trip")) in Pins.read(settings.state.value.libraryPins))
    compose.onNodeWithTag("pin:${Route.Album(id("trip"))}").assertIsDisplayed().performClick()
    assertEquals(listOf<Route>(Route.Album(id("trip"))), opened)
  }
}
