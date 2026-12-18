package de.opennoodle.gallery.feature.library

import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import de.opennoodle.gallery.core.model.grid.WidgetSize
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assert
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

  // ---- edit mode (#1425, slice 10)

  private fun album(name: String, n: Int) = Album(id(name), name, "", 0, 0, details(RowKey(0, n.toLong())), false, AlbumOrder.NewestFirst, n, null, null, null, null, false)

  private fun section(s: CollectionsSection) = CollectionsWidgetId.Section(s)

  /** Given the untouched page, when Edit page is tapped, then each widget has its −; when Done is tapped, then they go. */
  @Test
  fun `Edit page puts the page in edit mode, and Done takes it out`() {
    everything()
    show()
    compose.onNodeWithTag("hide-people").assertDoesNotExist()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    compose.onNodeWithTag("hide-people").assertExists()
    compose.onNodeWithTag("collections-edit").assertDoesNotExist()
    scrollTo("collections-done")
    compose.onNodeWithTag("collections-done").performClick()
    compose.onNodeWithTag("hide-people").assertDoesNotExist()
  }

  /** Given edit mode, when People's − is tapped, then People is not drawn, is stored hidden and listed under Hidden; its + brings it back. */
  @Test
  fun `a widget's minus hides it under Hidden, and its plus brings it back`() {
    everything()
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    compose.onNodeWithTag("hide-people").performClick()
    compose.onNodeWithTag("shelf:people").assertDoesNotExist()
    val c = model.layoutContext(host.tabs, null)
    assertTrue(section(CollectionsSection.People) in model.layout.value.hiddenIds(c))
    compose.onNodeWithText("People hidden").assertExists()
    scrollTo("collections-restore-people")
    compose.onNodeWithTag("collections-restore-people").performClick()
    compose.waitForIdle()
    assertTrue(section(CollectionsSection.People) !in model.layout.value.hiddenIds(c))
    compose.onNodeWithTag("shelf:people").assertExists()
  }

  /** Given a changed layout, when Reset is confirmed, then the page is the untouched one; Undo brings the changed one back. */
  @Test
  fun `Reset asks first, then puts the page back, and Undo undoes it`() {
    everything()
    val c = model.layoutContext(host.tabs, null)
    val changed = model.layout.value.hide(section(CollectionsSection.People), c)
    model.setLayout(changed)
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    scrollTo("collections-reset")
    compose.onNodeWithTag("collections-reset").performClick()
    assertTrue(model.layout.value.isSameArrangement(changed))
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertTrue(model.layout.value.isSameArrangement(CollectionsLayout.defaults))
    compose.onNodeWithText("Undo").performClick()
    compose.waitForIdle()
    assertTrue(model.layout.value.isSameArrangement(changed))
  }

  /** Given twelve albums, when the Albums widget's menu makes it small, large, then extra large, then each size shows more of them. */
  @Test
  fun `a bigger size shows more albums, chosen from the widget's menu`() {
    everything()
    val list = MutableStateFlow((1..12).map { album("a$it", it) })
    val views = CollectionsViews()
    for (size in listOf(de.opennoodle.gallery.core.model.grid.WidgetSize.Small, de.opennoodle.gallery.core.model.grid.WidgetSize.Large, de.opennoodle.gallery.core.model.grid.WidgetSize.ExtraLarge)) {
      views.register(CollectionsSection.Albums, size, albumsWidget(list, pictures, size))
    }
    slots = LibrarySlots(albums = albumsShelf(list, pictures), rows = slots.rows, views = views)
    show()
    fun shown() = compose.onAllNodes(SemanticsMatcher("album") { n -> n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("album:") == true }).fetchSemanticsNodes().size
    val counts = listOf("small", "large", "xlarge").map { wire ->
      compose.onNodeWithTag("collections-albums").performTouchInput { longClick() }
      compose.onNodeWithTag("menu-size").performClick()
      compose.onNodeWithTag("menu-size-$wire").performClick()
      compose.waitForIdle()
      assertEquals(wire, model.layout.value.grid.widgets.single { it.id == "albums" }.size)
      shown()
    }
    assertEquals(counts.sorted().distinct(), counts)
    assertEquals(12, counts.last())
  }

  /** Given edit mode, then a widget offers TalkBack the four moves and Hide, and says its size; a move is announced. */
  @Test
  fun `in edit mode TalkBack moves and hides a widget by actions`() {
    everything()
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    val people = compose.onNodeWithTag("collections-people")
    val actions = people.fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(listOf("Move earlier", "Move later", "Move to start", "Move to end", "Hide"), actions.map { it.label })
    compose.runOnIdle { actions.first().action() }
    compose.waitForIdle()
    val c = model.layoutContext(host.tabs, null)
    val order = model.layout.value.drawn(c).map { it.id }
    assertTrue(order.indexOf(section(CollectionsSection.People)) < order.indexOf(section(CollectionsSection.RecentlyAdded)))
  }

  /** Given a pin in the row, when it is placed on the page, then it is a widget of the page and the row goes; Put back returns it. */
  @Test
  fun `a pin is placed on the page from edit mode and put back from its menu`() {
    everything()
    val favorites = Pins.write(listOf(Route.Photos(PhotoList.Favorites))).single()
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    scrollTo("collections-place-$favorites")
    compose.onNodeWithTag("collections-place-$favorites").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("collections-pin:$favorites").assertExists()
    scrollTo("collections-done")
    compose.onNodeWithTag("collections-done").performClick()
    compose.onNodeWithTag("collections-pin:$favorites").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-put-back").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("collections-pin:$favorites").assertDoesNotExist()
    compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Favorites)}").assertExists()
  }

  /** Given a pin on the page in edit mode, when its − is tapped, then it is unpinned; Undo pins it on the page again. */
  @Test
  fun `a pin's minus unpins it, and Undo brings it back`() {
    everything()
    val favorites = Pins.write(listOf(Route.Photos(PhotoList.Favorites))).single()
    val placed = model.layout.value.place(favorites, 1, model.layoutContext(host.tabs, null))
    model.setLayout(placed)
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    compose.onNodeWithTag("hide-pin:$favorites").performClick()
    compose.waitForIdle()
    assertTrue(Route.Photos(PhotoList.Favorites) !in Pins.read(settings.state.value.libraryPins))
    compose.onNodeWithText("Undo").performClick()
    compose.waitForIdle()
    assertTrue(Route.Photos(PhotoList.Favorites) in Pins.read(settings.state.value.libraryPins))
    compose.onNodeWithTag("collections-pin:$favorites").assertExists()
  }

  // ---- pin widgets and mosaics (#1425)

  private val favorites get() = Pins.write(listOf(Route.Photos(PhotoList.Favorites))).single()
  private val photoOpened = ArrayList<Pair<TimelineScope, RowKey>>()

  /** Favorites placed on the page at [size], with [count] photos, and the viewer's hook listening. */
  private fun favoritesAt(size: WidgetSize, count: Int = 12) {
    everything()
    photos(PhotoList.Favorites, count)
    slots = LibrarySlots(albums = slots.albums, spaces = slots.spaces, people = slots.people, rows = slots.rows, openPhoto = { s, r -> photoOpened += s to r })
    model.setLayout(model.layout.value.place(favorites, 1, model.layoutContext(host.tabs, null), size))
    show()
  }

  private fun photosShown() = compose.onAllNodes(SemanticsMatcher("a photo") { n -> n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("pin-photo-") == true })
    .fetchSemanticsNodes().size

  /**
   * Given Favorites pinned on the page at medium with 12 photos, then a mosaic of its first five; when the third is tapped, then the viewer
   * opens on it among Favorites' photos; when its name is tapped, then Favorites opens.
   */
  @Test
  fun `a pin at medium is a mosaic of five photos, a photo opens the viewer and the name the page`() {
    favoritesAt(WidgetSize.Medium)
    assertEquals(5, photosShown())
    compose.onNodeWithTag("pin-photo-2").assertIsDisplayed().performClick()
    assertEquals(listOf<Pair<TimelineScope, RowKey>>(TimelineScope.Favorites to snapshot(12).key(2)), photoOpened)
    assertTrue("no page under the viewer", opened.isEmpty())
    compose.onNodeWithTag("pin-name", useUnmergedTree = true).assert(hasStateDescription("12 items")).performClick()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.Favorites)), opened)
  }

  /** Given a pin at large, then nine photos, three by three, filling the widget. */
  @Test
  fun `a pin at large is a mosaic of nine photos`() {
    favoritesAt(WidgetSize.Large)
    assertEquals(9, photosShown())
    val widget = compose.onNodeWithTag("pin-widget:$favorites").getBoundsInRoot()
    val first = compose.onNodeWithTag("pin-photo-0").getBoundsInRoot()
    val last = compose.onNodeWithTag("pin-photo-8").getBoundsInRoot()
    assertEquals(widget.left.value, first.left.value, .5f)
    assertEquals(widget.right.value, last.right.value, .5f)
    assertEquals(widget.bottom.value, last.bottom.value, .5f)
  }

  /** Given fewer photos than the mosaic holds, then each is shown and they fill it; given none, then the cover with its name. */
  @Test
  fun `a mosaic of few photos shows each, an empty one is the cover`() {
    favoritesAt(WidgetSize.Medium, count = 3)
    assertEquals(3, photosShown())
    val widget = compose.onNodeWithTag("pin-widget:$favorites").getBoundsInRoot()
    assertEquals(widget.right.value, compose.onNodeWithTag("pin-photo-2").getBoundsInRoot().right.value, .5f)
    assertEquals(widget.bottom.value, compose.onNodeWithTag("pin-photo-2").getBoundsInRoot().bottom.value, .5f)
    compose.runOnIdle { timelines.open(PhotoList.Favorites.scope, 0) }
    compose.waitForIdle()
    assertEquals(0, photosShown())
    compose.onNodeWithTag("pin-cover").assertExists()
  }

  /** Given no server, then a medium pin is its cover, the same size, and opens its page. */
  @Test
  fun `offline, a mosaic is its cover`() {
    facts.value = LibraryFacts(gallery, isOnline = false)
    favoritesAt(WidgetSize.Medium)
    assertEquals(0, photosShown())
    compose.onNodeWithTag("pin-cover").performClick()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.Favorites)), opened)
  }

  /** Given a strip pin, then its count under its name; a tile has none. */
  @Test
  fun `a strip pin says how many photos, a tile does not`() {
    favoritesAt(WidgetSize.Strip)
    compose.onNodeWithTag("pin-count", useUnmergedTree = true).assertTextEquals("12")
    compose.runOnIdle { model.setLayout(model.layout.value.resize(CollectionsWidgetId.Pin(favorites), WidgetSize.Tile, model.layoutContext(host.tabs, null))) }
    compose.waitForIdle()
    compose.onNodeWithTag("pin-count", useUnmergedTree = true).assertDoesNotExist()
  }

  /** Given the Pinned row at medium, then its cards are twice the size of the row's. */
  @Test
  fun `the Pinned row at medium has cards twice the size`() {
    everything()
    show()
    val row = compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Favorites)}").getBoundsInRoot().let { it.right - it.left }.value
    val pinned = CollectionsWidgetId.Section(CollectionsSection.Pinned)
    compose.runOnIdle { model.setLayout(model.layout.value.resize(pinned, WidgetSize.Medium, model.layoutContext(host.tabs, null))) }
    compose.waitForIdle()
    assertEquals(row * 2, compose.onNodeWithTag("pin:${Route.Photos(PhotoList.Favorites)}").getBoundsInRoot().let { it.right - it.left }.value, .5f)
  }

  /**
   * Given Recently added with 12 photos, then at tile size it is today's quick tile; made small it is its pin widget, the cover with its
   * count; made medium a mosaic of its first five, whose third opens the viewer within Recently added (iOS: the lists reuse the pin widget).
   */
  @Test
  fun `a list shows more as it grows, a mosaic at medium`() {
    everything()
    photos(PhotoList.RecentlyAdded, 12)
    slots = LibrarySlots(albums = slots.albums, spaces = slots.spaces, people = slots.people, rows = slots.rows, openPhoto = { s, r -> photoOpened += s to r })
    show()
    val recent = CollectionsWidgetId.Section(CollectionsSection.RecentlyAdded)
    compose.onNodeWithTag("quick:RecentlyAdded").assertExists()
    fun resize(size: WidgetSize) {
      compose.runOnIdle { model.setLayout(model.layout.value.resize(recent, size, model.layoutContext(host.tabs, null))) }
      compose.waitForIdle()
    }
    resize(WidgetSize.Small)
    compose.onNodeWithTag("quick:RecentlyAdded").assertDoesNotExist()
    compose.onNodeWithTag("pin-count", useUnmergedTree = true).assertTextEquals("12")
    resize(WidgetSize.Medium)
    assertEquals(5, photosShown())
    compose.onNodeWithTag("pin-photo-2").performClick()
    assertEquals(listOf<Pair<TimelineScope, RowKey>>(TimelineScope.RecentlyAdded to snapshot(12).key(2)), photoOpened)
    compose.onNodeWithTag("pin-name", useUnmergedTree = true).performClick()
    assertEquals(listOf<Route>(Route.Photos(PhotoList.RecentlyAdded)), opened)
  }

  // ---- edit mode: Pin something and the size label (#1425)

  /** Given edit mode, when Pin something is tapped and Videos chosen, then Videos is pinned and the page stays in edit mode. */
  @Test
  fun `in edit mode Pin something opens the pin sheet, and a choice is pinned`() {
    everything()
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    scrollTo("collections-pin-something")
    compose.onNodeWithTag("collections-pin-something").performClick()
    compose.onNodeWithTag("add-pin-sheet").assertExists()
    compose.onNodeWithTag("candidate:${Route.Photos(PhotoList.Videos)}").performScrollTo().performClick()
    compose.waitForIdle()
    assertTrue(Route.Photos(PhotoList.Videos) in Pins.read(settings.state.value.libraryPins))
    compose.onNodeWithTag("add-pin-sheet").assertDoesNotExist()
    compose.onNodeWithTag("collections-done").assertExists()
  }

  /**
   * Given edit mode with the Pinned row hidden, when Videos is pinned from Pin something, then it lands as a tile at the start of the page,
   * never out of sight, and its toast's Undo unpins it and takes its tile away, the row still hidden (iOS: one step of the page's undo).
   */
  @Test
  fun `a pin added in edit mode is undone by its toast, its tile too`() {
    everything()
    val c = model.layoutContext(host.tabs, null)
    model.setLayout(model.layout.value.hide(CollectionsWidgetId.Section(CollectionsSection.Pinned), c))
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    scrollTo("collections-pin-something")
    compose.onNodeWithTag("collections-pin-something").performClick()
    compose.onNodeWithTag("candidate:${Route.Photos(PhotoList.Videos)}").performScrollTo().performClick()
    compose.waitForIdle()
    val videos = Pins.write(listOf(Route.Photos(PhotoList.Videos))).single()
    assertEquals(CollectionsWidgetId.Pin(videos), model.layout.value.drawn(model.layoutContext(host.tabs, null)).first().id)
    compose.onNodeWithText("Undo").performClick()
    compose.waitForIdle()
    assertTrue(Route.Photos(PhotoList.Videos) !in Pins.read(settings.state.value.libraryPins))
    assertTrue("its tile gone with it", model.layout.value.drawn(model.layoutContext(host.tabs, null)).none { it.id is CollectionsWidgetId.Pin })
    assertTrue("the row still hidden", CollectionsSection.Pinned.wire in model.layout.value.grid.hidden)
  }

  /** Given a pin on the page and the Pinned row hidden, then its menu does not offer to put it back there, where it would be out of sight. */
  @Test
  fun `a pin is not offered back into a hidden row`() {
    everything()
    val c = model.layoutContext(host.tabs, null)
    model.setLayout(model.layout.value.place(favorites, 1, c).hide(CollectionsWidgetId.Section(CollectionsSection.Pinned), c))
    show()
    compose.onNodeWithTag("collections-pin:$favorites").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-put-back").assertDoesNotExist()
  }

  /**
   * Given edit mode entered from Edit page (the page was drawn out of it first) and People made large by a tap on its handle, when People
   * is held 250 ms and carried down, then it is lifted (its gap shows) and no menu opens; let go below Places, it is stored after Places
   * at its new size.
   */
  @Test
  fun `in edit mode a widget held a moment is lifted and carried`() {
    everything()
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    compose.waitForIdle()
    scrollTo("collections-people")
    compose.onNodeWithTag("resize-people").performClick()
    compose.waitForIdle()
    val people = compose.onNodeWithTag("collections-people").getBoundsInRoot()
    val places = compose.onNodeWithTag("collections-places").getBoundsInRoot()
    val start = androidx.compose.ui.geometry.Offset(((people.left + people.right) / 2).value, ((people.top + people.bottom) / 2).value)
    val end = androidx.compose.ui.geometry.Offset(start.x, places.bottom.value + 10f)
    compose.mainClock.autoAdvance = false
    val root = compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst()
    root.performTouchInput { down(start) }
    compose.mainClock.advanceTimeBy(250)
    for (i in 1..20) {
      root.performTouchInput { moveTo(start + (end - start) * (i / 20f)) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.mainClock.advanceTimeBy(300)
    compose.onNodeWithTag("collections-gap").assertExists()
    compose.onNodeWithTag("widget-menu").assertDoesNotExist()
    root.performTouchInput { up() }
    compose.mainClock.advanceTimeBy(1_000)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    val order = model.layout.value.drawn(model.layoutContext(host.tabs, null)).map { it.id }
    assertTrue("$order", order.indexOf(section(CollectionsSection.People)) > order.indexOf(section(CollectionsSection.Places)))
    assertEquals("large", model.layout.value.grid.widgets.single { it.id == "people" }.size)
  }

  /**
   * Given edit mode entered from People's menu (Edit page), when People is held 250 ms and carried below Places, then it is lifted (its
   * gap shows) and no menu opens; let go, it is stored after Places.
   */
  @Test
  fun `in edit mode entered from a widget's menu a widget held a moment is carried`() {
    everything()
    show()
    scrollTo("collections-people")
    compose.onNodeWithTag("collections-people").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-edit").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("hide-people").assertExists()
    carry("collections-people", below = "collections-places")
    val order = model.layout.value.drawn(model.layoutContext(host.tabs, null)).map { it.id }
    assertTrue("$order", order.indexOf(section(CollectionsSection.People)) > order.indexOf(section(CollectionsSection.Places)))
  }

  /** Given edit mode entered from People's menu, when People is held still for 600 ms, then it is lifted and its menu does not open. */
  @Test
  fun `in edit mode entered from a widget's menu a hold lifts and opens no menu`() {
    everything()
    show()
    scrollTo("collections-people")
    compose.onNodeWithTag("collections-people").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-edit").performClick()
    compose.waitForIdle()
    val people = compose.onNodeWithTag("collections-people").getBoundsInRoot()
    val at = androidx.compose.ui.geometry.Offset(((people.left + people.right) / 2).value, ((people.top + people.bottom) / 2).value)
    compose.mainClock.autoAdvance = false
    val root = compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst()
    root.performTouchInput { down(at) }
    compose.mainClock.advanceTimeBy(600)
    compose.onNodeWithTag("collections-gap").assertExists()
    compose.onNodeWithTag("widget-menu").assertDoesNotExist()
    root.performTouchInput { up() }
    compose.mainClock.advanceTimeBy(1_000)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    compose.onNodeWithTag("widget-menu").assertDoesNotExist()
  }

  /** Given edit mode, when People is lifted and held still in the middle of the page, then the page does not scroll by itself. */
  @Test
  fun `a widget lifted and held mid-page leaves the page where it is`() {
    everything()
    // Tall enough that People is in the middle of the page without scrolling.
    show(DpSize(412.dp, 1300.dp))
    compose.onNodeWithTag("collections-people").performTouchInput { longClick() }
    compose.onNodeWithTag("menu-edit").performClick()
    compose.waitForIdle()
    val people = compose.onNodeWithTag("collections-people").getBoundsInRoot()
    val window = compose.onNodeWithTag("library").getBoundsInRoot()
    assertTrue("mid-page: $people $window", people.top > window.top + 150.dp && people.bottom < window.bottom - 150.dp)
    val before = compose.onNodeWithTag("collections-places").getBoundsInRoot().top
    val at = androidx.compose.ui.geometry.Offset(((people.left + people.right) / 2).value, ((people.top + people.bottom) / 2).value)
    compose.mainClock.autoAdvance = false
    val root = compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst()
    root.performTouchInput { down(at) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.onNodeWithTag("collections-gap").assertExists()
    assertEquals(before, compose.onNodeWithTag("collections-places").getBoundsInRoot().top)
    root.performTouchInput { up() }
    compose.mainClock.advanceTimeBy(1_000)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
  }

  /** Holds [tag] 250 ms, carries it to just below [below], checks it is lifted and no menu is open, and lets go. */
  private fun carry(tag: String, below: String) {
    val from = compose.onNodeWithTag(tag).getBoundsInRoot()
    val to = compose.onNodeWithTag(below).getBoundsInRoot()
    val start = androidx.compose.ui.geometry.Offset(((from.left + from.right) / 2).value, ((from.top + from.bottom) / 2).value)
    val end = androidx.compose.ui.geometry.Offset(start.x, to.bottom.value + 10f)
    compose.mainClock.autoAdvance = false
    val root = compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst()
    root.performTouchInput { down(start) }
    compose.mainClock.advanceTimeBy(250)
    for (i in 1..20) {
      root.performTouchInput { moveTo(start + (end - start) * (i / 20f)) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.mainClock.advanceTimeBy(300)
    compose.onNodeWithTag("collections-gap").assertExists()
    compose.onNodeWithTag("widget-menu").assertDoesNotExist()
    root.performTouchInput { up() }
    compose.mainClock.advanceTimeBy(1_000)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
  }

  /** Given edit mode, while a widget's handle is dragged, then a label says the size it will be; let go, the label goes. */
  @Test
  fun `a handle dragged shows the size it will be`() {
    everything()
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    compose.waitForIdle()
    val handle = compose.onNodeWithTag("resize-favorites").getBoundsInRoot().let { androidx.compose.ui.geometry.Offset(((it.left + it.right) / 2).value, ((it.top + it.bottom) / 2).value) }
    compose.mainClock.autoAdvance = false
    val root = compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst()
    root.performTouchInput { down(handle) }
    for (i in 1..12) {
      root.performTouchInput { moveTo(handle + androidx.compose.ui.geometry.Offset(12f * i, 10f * i)) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.onNodeWithTag("collections-size-label").assertExists()
    root.performTouchInput { up() }
    compose.mainClock.advanceTimeBy(500)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    compose.onNodeWithTag("collections-size-label").assertDoesNotExist()
  }

  /**
   * Given Favorites at small in edit mode, when a finger comes down 12 dp in and up from its handle's touch square and drags, then the
   * handle takes it and the size label shows (#1425; iOS `HandleReach`).
   */
  @Test
  fun `a handle takes a touch a little in from its square`() {
    everything()
    val favorites = CollectionsWidgetId.Section(CollectionsSection.Favorites)
    model.setLayout(model.layout.value.resize(favorites, WidgetSize.Small, model.layoutContext(host.tabs, null)))
    show()
    scrollTo("collections-edit")
    compose.onNodeWithTag("collections-edit").performClick()
    compose.waitForIdle()
    val square = compose.onNodeWithTag("resize-favorites").getBoundsInRoot()
    val start = androidx.compose.ui.geometry.Offset(square.left.value - 12f, square.top.value - 12f)
    compose.mainClock.autoAdvance = false
    val root = compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst()
    root.performTouchInput { down(start) }
    for (i in 1..12) {
      root.performTouchInput { moveTo(start + androidx.compose.ui.geometry.Offset(12f * i, 10f * i)) }
      compose.mainClock.advanceTimeBy(32)
    }
    compose.onNodeWithTag("collections-size-label").assertExists()
    root.performTouchInput { up() }
    compose.mainClock.advanceTimeBy(500)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
  }
}
