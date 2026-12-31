package de.opennoodle.gallery.feature.places

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapSettings
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import de.opennoodle.gallery.ui.map.MapPosition
import de.opennoodle.gallery.ui.map.MarkerIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/** `map.widget.dart`, `map_settings_sheet.dart`, `map_bottom_sheet.widget.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class MapScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val engine = FakeEngine()
  private val whereabouts = FakeWhereabouts()
  private val kit = MapKit(engine, whereabouts, { false }, { })
  private val server = MapServer("https://x/light", "https://x/dark")
  private val europe = GeoBounds(40.0, 0.0, 60.0, 20.0)
  private val scope = TimelineScope.Map(europe)
  private val index = MarkerIndex(markers(GeoPoint(52.5, 13.4), GeoPoint(48.9, 2.3), GeoPoint(48.9, 2.3)))
  private val clusters = index.clusters(GeoBounds.World, 5.0)
  private var state by mutableStateOf(MapPageState(MapSettings(), server, index, clusters, shown(9, scope)))
  private val seen = ArrayList<Pair<GeoBounds, Double>>()
  private val photos = ArrayList<Pair<AssetRef, TimelineScope>>()
  private var backs = 0
  private var at: GeoPoint? = null
  private var hasViewer = true
  private var isOnTop by mutableStateOf(true)
  private var searched by mutableStateOf<String?>(null)
  private val everywhere = ArrayList<String>()

  private val actions = object : MapActions {
    override fun shows(bounds: GeoBounds, zoom: Double) {
      seen += bounds to zoom
    }

    override fun choose(edit: (MapSettings) -> MapSettings) {
      state = MapPageState(edit(state.settings), state.server, state.index, state.clusters, state.photos)
    }

    override suspend fun details(rows: List<RowKey>): List<AssetDetails> = rows.map { details(it.low) }
    override fun back() {
      backs++
    }
  }

  private val open = OpenPhoto { photo, among -> photos += photo to among }
  private val plain by lazy { PlainPhotos(open.takeIf { hasViewer }) }

  @Composable
  private fun Content(size: DpSize = Phone, dark: Boolean = false) = Window(size, dark) {
    MapScreen(state, at, kit, pictures, plain, open.takeIf { hasViewer }, actions, isOnTop = isOnTop, searched = searched, onSearchEverywhere = { everywhere += it })
  }

  private fun show(size: DpSize = Phone, dark: Boolean = false) {
    compose.setContent { Content(size, dark) }
    compose.waitForIdle()
  }

  @Test
  fun `clearing a selection brings back grouping and the dock without leaving the map`() {
    val shown = (state.photos as PhotosState.Shown).photos
    compose.setContent {
      val work = rememberCoroutineScope()
      if (plain.selection == null) plain.selection = Selection(work, shown.source, null)
      CompositionLocalProvider(LocalPageDock provides dock) { Content() }
    }
    compose.runOnIdle { plain.selection!!.set(shown.snapshot, 0..1, true) }
    compose.onNodeWithTag("grouping:All").assertDoesNotExist()
    assertTrue(dock.selecting)
    compose.onNodeWithTag("stop-selecting").performClick()
    compose.onNodeWithTag("grouping:All").assertExists()
    assertFalse(dock.selecting)
    assertEquals(0, backs)
  }

  @Test
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Content() } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
  }

  @Test
  fun `the map says where it rests, and what is there is marked and listed`() {
    show()
    assertEquals(listOf(europe to 5.0), seen)
    compose.onNodeWithTag("map-count").assertTextEquals("9 photos")
    compose.waitUntil(5_000) { engine.content.markers.size == 2 }
    compose.onAllNodesWithTag("photo")[0].assertExists()
  }

  @Test
  fun `a photo alone opens among those in sight, more than one are looked at from nearer`() {
    show()
    compose.waitUntil(5_000) { engine.content.markers.size == 2 }
    compose.runOnIdle { engine.listener!!.onMarker(engine.content.markers.single { it.at.latitude == 52.5 }.id) }
    compose.waitForIdle()
    assertEquals(RowKey(0, 1) to scope, photos.single().let { it.first.row to it.second })
    compose.runOnIdle { engine.listener!!.onMarker(engine.content.markers.single { it.at.latitude != 52.5 }.id) }
    compose.waitForIdle()
    assertEquals(1, photos.size)
    compose.runOnIdle { engine.listener!!.onMarker("77 1 +") }
    assertEquals("one that went meanwhile", 1, photos.size)
  }

  @Test
  fun `a photo opened before the list has come is among the photos of the filter chosen last`() {
    state = MapPageState(MapSettings(), server, index, clusters, PhotosState.Loading)
    show()
    compose.waitUntil(5_000) { engine.content.markers.size == 2 }
    compose.runOnIdle { actions.choose { it.copy(filter = MapFilter(partners = true)) } }
    compose.waitForIdle()
    compose.runOnIdle { engine.listener!!.onMarker(engine.content.markers.single { it.at.latitude == 52.5 }.id) }
    compose.waitForIdle()
    assertEquals(MapFilter(partners = true), (photos.single().second as TimelineScope.Map).filter)
  }

  @Test
  fun `a photo that is not on the list yet opens among those of its own spot`() {
    // The map moved, and the list below is still that of where it was.
    state = MapPageState(MapSettings(), server, index, clusters, shown(9, scope, first = 100))
    show()
    compose.waitUntil(5_000) { engine.content.markers.size == 2 }
    compose.runOnIdle { engine.listener!!.onMarker(engine.content.markers.single { it.at.latitude == 52.5 }.id) }
    compose.waitForIdle()
    val (photo, among) = photos.single()
    assertEquals(RowKey(0, 1), photo.row)
    assertEquals(TimelineScope.Map(clusters.single { it.count == 1 }.bounds), among)
  }

  @Test
  fun `the list opens photos too, and nothing does without a viewer`() {
    hasViewer = false
    show()
    compose.waitUntil(5_000) { engine.content.markers.size == 2 }
    compose.runOnIdle { engine.listener!!.onMarker(engine.content.markers[0].id) }
    compose.waitForIdle()
    assertTrue(photos.isEmpty())
    assertNull(compose.onAllNodesWithTag("photo")[0].fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))
  }

  @Test
  fun `it opens near a place it was sent to`() {
    at = GeoPoint(-18.0, 178.0)
    show()
    assertEquals(MapPosition(GeoPoint(-18.0, 178.0), 12.0), engine.state!!.position)
  }

  private fun found(places: Set<String>?, vararg points: GeoPoint) {
    val index = MarkerIndex(markers(*points))
    state = MapPageState(MapSettings(), server, index, index.clusters(GeoBounds.World, 5.0), shown(points.size, scope), places)
  }

  @Test
  fun `where the search's keyboard leaves little of the map its zoom buttons give way to the settings' button`() {
    searched = ""
    show(DpSize(400.dp, 640.dp))
    compose.onNodeWithTag("zoom-in").assertExists()
    keyboard(330)
    compose.onNodeWithTag("map-settings").assertExists()
    compose.onAllNodesWithTag("zoom-in").assertCountEquals(0)
    keyboard(0)
    compose.onNodeWithTag("zoom-in").assertExists()
  }

  private fun keyboard(height: Int) {
    compose.runOnIdle {
      val insets = android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, height)).build()
      compose.activity.window.decorView.dispatchApplyWindowInsets(insets)
    }
    compose.waitForIdle()
  }

  @Test
  fun `neither the search nor its keyboard moves the map or the sheet over it`() {
    for (size in listOf(Phone, Tablet)) assertStays(size)
  }

  private var size by mutableStateOf(Phone)
  private val dock = PageDock().apply { tabs = 88.dp }
  private var isDrawn = false

  private fun assertStays(of: DpSize) {
    size = of
    searched = null
    if (!isDrawn) compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Content(size) } }
    isDrawn = true
    keyboard(0)
    fun top() = compose.onNodeWithTag("map-count").fetchSemanticsNode().boundsInRoot.top
    val room = engine.room.calculateBottomPadding()
    val top = top()
    compose.runOnIdle { searched = "" }
    compose.waitForIdle()
    assertEquals("$of, the search open", room to top, engine.room.calculateBottomPadding() to top())
    keyboard(300)
    assertEquals("$of, its keyboard up", room to top, engine.room.calculateBottomPadding() to top())
    // What can be pressed stays clear of the field over the keyboard.
    val here = compose.onNodeWithTag("my-location").fetchSemanticsNode().boundsInRoot
    assertTrue("$of $here", here.bottom <= of.height.value - 300 - 72)
    keyboard(0)
    compose.runOnIdle { searched = null }
    compose.waitForIdle()
    assertEquals("$of, the search closed", room to top, engine.room.calculateBottomPadding() to top())
  }

  @Test
  fun `what is no place is said, and offered to the Library with what was typed`() {
    show()
    compose.onAllNodesWithTag("map-search-everywhere").assertCountEquals(0)
    compose.runOnIdle {
      searched = "dog"
      found(emptySet())
    }
    compose.onNodeWithTag("map-note", useUnmergedTree = true).assertExists()
    compose.onNodeWithText("No places match").assertExists()
    compose.onNodeWithTag("map-search-everywhere").performClick()
    assertEquals(listOf("dog"), everywhere)
    compose.runOnIdle {
      searched = "berlin"
      found(setOf("Berlin"), GeoPoint(52.5, 13.4))
    }
    compose.onAllNodesWithTag("map-search-everywhere").assertCountEquals(0)
  }

  @Test
  fun `where it was and what was open survive the process`() {
    val restored = StateRestorationTester(compose)
    restored.setContent { Content() }
    compose.waitForIdle()
    compose.runOnIdle { engine.state!!.settle(MapPosition(GeoPoint(10.0, 20.0), 9.0), GeoBounds(9.0, 19.0, 11.0, 21.0)) }
    compose.onNodeWithTag("grouping:Months").performClick()
    compose.onNodeWithTag("map-settings").performClick()
    restored.emulateSavedInstanceStateRestore()
    assertEquals(MapPosition(GeoPoint(10.0, 20.0), 9.0), engine.state!!.position)
    compose.onNodeWithTag("map-options").assertExists()
    compose.onNodeWithTag("grouping:Months").assertIsSelected()
  }

  @Test
  fun `grouping begins with All and is the map's own`() {
    show()
    compose.onNodeWithTag("grouping:All").assertIsSelected()
    val before = state
    compose.onNodeWithTag("grouping:Months").performClick()
    compose.onNodeWithTag("grouping:Months").assertIsSelected()
    assertEquals(before, state)
  }

  @Test
  fun `the phone's place is shown, or that it cannot be told`() {
    show()
    compose.onNodeWithTag("my-location").performClick()
    compose.waitForIdle()
    assertEquals(GeoPoint(47.0, 8.0), engine.content.here)
    whereabouts.at = null
    compose.onNodeWithTag("my-location").performClick()
    compose.onNodeWithText("Cannot get user's location").assertExists()
    assertEquals("where it was last stays marked", GeoPoint(47.0, 8.0), engine.content.here)
  }

  @Test
  fun `who cannot see it is told what it shows, and zooms without fingers`() {
    show()
    val map = compose.onNodeWithTag("map").fetchSemanticsNode().config
    assertEquals(listOf("Map"), map[SemanticsProperties.ContentDescription])
    assertEquals("9 photos", map[SemanticsProperties.StateDescription])
    val actions = map[SemanticsActions.CustomActions]
    assertEquals(listOf("Zoom in", "Zoom out"), actions.map { it.label })
    compose.onNodeWithTag("zoom-in").performSemanticsAction(SemanticsActions.OnClick)
    compose.onNodeWithTag("zoom-out").performSemanticsAction(SemanticsActions.OnClick)
  }

  @Test
  fun `under another page the engine rests`() {
    show()
    assertTrue(engine.isActive)
    isOnTop = false
    compose.waitForIdle()
    assertFalse(engine.isActive)
  }

  @Test
  fun `the map is as dark as it was said to be`() {
    show(dark = true)
    assertEquals("https://x/dark", engine.look!!.style)
    state = MapPageState(MapSettings(ThemeChoice.Light), server, index, clusters, shown(9, scope))
    compose.waitForIdle()
    assertEquals("https://x/light", engine.look!!.style)
  }

  @Test
  fun `a map that shows nothing, one that has nothing, one that is turned off`() {
    state = MapPageState(MapSettings(), server, index, emptyList(), shown(0, scope))
    show()
    compose.onNodeWithTag("map-count").assertTextEquals("No photos in this area")
    compose.onAllNodesWithTag("map-note").assertCountEquals(0)
    state = MapPageState(MapSettings(), server, MarkerIndex(markers()), emptyList(), shown(0, scope))
    compose.waitForIdle()
    compose.onNodeWithText("No photos with a location").assertExists()
    state = MapPageState(MapSettings(), MapServer(isOff = true))
    compose.waitForIdle()
    compose.onNodeWithTag("map-off").assertExists()
    compose.onNodeWithTag("back").performClick()
    assertEquals(1, backs)
  }

  @Test
  fun `a list that cannot be read says so, beside a map that can`() {
    var retried = 0
    state = MapPageState(MapSettings(), server, index, clusters, PhotosState.Failed { retried++ })
    show()
    compose.onNodeWithTag("photos-failed").assertExists()
    // Below the map on a phone, where the sheet may cover it: as TalkBack presses it.
    compose.onNodeWithTag("photos-failed-retry").performSemanticsAction(SemanticsActions.OnClick)
    assertEquals(1, retried)
    compose.onNodeWithTag("map").assertExists()
  }

  @Test
  fun `the photos share their drags with the sheet, and beside the map there is none`() {
    var size by mutableStateOf(Phone)
    compose.setContent { Content(size) }
    compose.waitForIdle()
    assertTrue(plain.isInSheet)
    size = Tablet
    compose.waitForIdle()
    assertFalse(plain.isInSheet)
  }

  @Test
  fun `where there is room the list is beside the map and nothing lies over it`() {
    show(Tablet)
    val map = compose.onNodeWithTag("map").fetchSemanticsNode().boundsInRoot
    val count = compose.onNodeWithTag("map-count").fetchSemanticsNode().boundsInRoot
    assertTrue("$map $count", count.left >= map.right)
    assertEquals(androidx.compose.ui.unit.Dp(0f), engine.room.calculateBottomPadding())
  }

  // Settings

  private val today = LocalDate.of(2026, 3, 1)

  private fun settings() = compose.setContent {
    Window { Box { MapSettingsContent(state.settings, actions::choose, today = today, zone = ZoneId.of("Europe/Berlin")) } }
  }

  private fun tap(tag: String) {
    compose.onNodeWithTag(tag).performScrollTo().performClick()
    compose.waitForIdle()
  }

  @Test
  fun `the theme follows the device until it is told not to`() {
    settings()
    compose.onNodeWithTag("map-theme-system").assertIsOn()
    compose.onAllNodesWithTag("map-theme-dark").assertCountEquals(0)
    tap("map-theme-system")
    assertEquals(ThemeChoice.Light, state.settings.theme)
    compose.onNodeWithTag("map-theme-dark").assertIsOff()
    tap("map-theme-dark")
    assertEquals(ThemeChoice.Dark, state.settings.theme)
    tap("map-theme-dark")
    assertEquals(ThemeChoice.Light, state.settings.theme)
    tap("map-theme-system")
    assertEquals(ThemeChoice.System, state.settings.theme)
  }

  @Test
  fun `favorites, archived and partners are switches of their own`() {
    settings()
    tap("map-favorites")
    tap("map-archived")
    tap("map-partners")
    assertEquals(MapFilter(onlyFavorites = true, archived = true, partners = true), state.settings.filter)
    tap("map-archived")
    assertEquals(MapFilter(onlyFavorites = true, partners = true), state.settings.filter)
  }

  @Test
  fun `so many days, or a range, and one ends the other`() {
    settings()
    compose.onNodeWithTag("map-reach:All").assertIsSelected()
    for ((reach, days) in listOf("Day" to 1, "Week" to 7, "Month" to 30, "Year" to 365, "ThreeYears" to 1096)) {
      tap("map-reach:$reach")
      assertEquals(days, state.settings.filter.days)
      compose.onNodeWithTag("map-reach:$reach").assertIsSelected()
    }
    tap("map-custom")
    assertEquals(MapFilter(), state.settings.filter)
    compose.onAllNodesWithTag("map-reach:All").assertCountEquals(0)
    actions.choose { it.copy(filter = it.filter.copy(from = 1_767_222_000_000)) }
    compose.waitForIdle()
    compose.onNodeWithText("January 1, 2026").assertExists()
    tap("map-from-clear")
    assertNull(state.settings.filter.from)
    actions.choose { it.copy(filter = it.filter.copy(to = 1_767_222_000_000)) }
    tap("map-custom")
    assertEquals(MapFilter(), state.settings.filter)
    compose.onNodeWithTag("map-reach:All").assertIsSelected()
  }

  @Test
  fun `a day is the start of it here`() {
    actions.choose { it.copy(filter = MapFilter(from = 1_767_222_000_000)) }
    settings()
    tap("map-from")
    compose.onNodeWithTag("date-ok").performClick()
    compose.waitForIdle()
    assertEquals("the day it was", 1_767_222_000_000, state.settings.filter.from)
  }

  @Test
  fun `a year that was chosen on another day is a year`() {
    assertEquals(Reach.Year, Reach.of(366))
    assertEquals(Reach.Year, Reach.of(365))
    assertEquals(Reach.ThreeYears, Reach.of(1095))
    assertEquals(null, Reach.of(5))
    assertEquals(Reach.All, Reach.of(0))
  }
}
