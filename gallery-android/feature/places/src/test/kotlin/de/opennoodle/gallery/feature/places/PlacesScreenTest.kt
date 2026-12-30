package de.opennoodle.gallery.feature.places

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import de.opennoodle.gallery.ui.map.MapPosition
import org.junit.Assert.assertEquals
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `place.page.dart`, `place_detail.page.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PlacesScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val engine = FakeEngine()
  private val berlin = GeoPoint(52.5, 13.4)
  private val server = MapServer("https://x/l", "https://x/d")
  private var state by mutableStateOf(PlacesState(listOf("Berlin", "Paris", "Zürich").map { place(it) }, berlin, server))
  private val opened = ArrayList<String>()
  private var maps = 0
  private var backs = 0

  @Composable
  private fun Places() = Window { PlacesScreen(state, engine, pictures, { opened += it }, { maps++ }, { backs++ }, searched = searched) }

  /** What the list's search holds, as App lends it while open; null: not searching. */
  private var searched by mutableStateOf<String?>(null)

  @Test
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Places() } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
  }

  @Test
  fun `each place with how many photos it has, below the map of home`() {
    compose.setContent { Places() }
    compose.onNodeWithTag("place:Paris").assertTextContains("12 items").performClick()
    assertEquals(listOf("Paris"), opened)
    compose.onNodeWithTag("map-card").performClick()
    assertEquals(1, maps)
    assertEquals(MapPosition(berlin, 8.0), engine.pictured.last().second)
  }

  @Test
  fun `the list's search finds a city by its name or its country, which it shows, and the map goes while text is typed`() {
    state = PlacesState(listOf(place("Berlin", country = "Germany"), place("Paris", country = "France"), place("Zürich", country = "Switzerland")), berlin, server)
    compose.setContent { Places() }
    compose.onAllNodesWithTag("places-search").assertCountEquals(0)
    compose.onAllNodesWithTag("place-country:Paris", useUnmergedTree = true).assertCountEquals(0)
    searched = ""
    compose.onNodeWithTag("map-card").assertExists()
    compose.onNodeWithTag("place-country:Paris", useUnmergedTree = true).assertTextContains("France")
    searched = "zurich"
    compose.onAllNodesWithTag("map-card").assertCountEquals(0)
    compose.onNodeWithTag("place:Zürich").assertExists()
    compose.onAllNodesWithTag("place:Paris").assertCountEquals(0)
    searched = "frnce"
    compose.onNodeWithTag("place:Paris").assertExists()
    searched = "nowhere"
    compose.onNodeWithTag("places-none").assertExists()
    compose.onNodeWithText("No places").assertExists()
    searched = null
    compose.onNodeWithTag("place:Paris").assertExists()
    compose.onNodeWithTag("back").performClick()
    assertEquals(1, backs)
  }

  @Test
  fun `before the list is read, and when there is nothing in it`() {
    state = PlacesState(server = server)
    compose.setContent { Places() }
    compose.onNodeWithTag("places-loading").assertExists()
    state = PlacesState(emptyList(), null, server)
    compose.waitForIdle()
    compose.onNodeWithTag("places-empty").assertExists()
    compose.onNodeWithText("No places").assertExists()
    state = PlacesState(emptyList(), berlin, server)
    compose.waitForIdle()
    compose.onNodeWithTag("map-card").assertExists()
  }

  @Test
  fun `offline the list is the same, and the map comes when its server does`() {
    engine.picture = null
    state = PlacesState(state.places, berlin, server.copy(isOnline = false))
    compose.setContent { Places() }
    compose.onNodeWithTag("place:Paris").assertExists()
    compose.waitForIdle()
    val before = engine.pictured.size
    state = PlacesState(state.places, berlin, server)
    compose.waitForIdle()
    assertEquals(before + 1, engine.pictured.size)
  }

  @Test
  fun `a server without maps has places and no way to a map`() {
    state = PlacesState(state.places, berlin, MapServer(isOff = true))
    compose.setContent { Places() }
    compose.onAllNodesWithTag("map-card").assertCountEquals(0)
    compose.onNodeWithTag("place:Paris").assertExists()
  }

  @Test
  fun `the Library's shelf leads to both, and is not there while there is nothing`() {
    compose.setContent { Window { PlacesShelf(state, engine, { opened += "list" }, { maps++ }) } }
    compose.onNodeWithTag("map-card").performClick()
    compose.onNodeWithTag("places-map").performClick()
    assertEquals(listOf("list") to 1, opened to maps)
    compose.onNodeWithText("3 Places").assertExists()
    state = PlacesState(emptyList(), null, server)
    compose.waitForIdle()
    compose.onAllNodesWithTag("places-shelf").assertCountEquals(0)
  }

  // One place

  private var place by mutableStateOf(PlaceState("Berlin", shown(40), berlin, server))
  private val photos = ArrayList<Pair<AssetRef, TimelineScope>>()
  private val shownAt = ArrayList<GeoPoint>()

  @Composable
  private fun Place() = Window {
    PlaceScreen(place, PlainPhotos { photo, among -> photos += photo to among }, { shownAt += it }, { backs++ })
  }

  @Test
  fun `a place gives the dock to the selection until it is cleared`() {
    val shown = (place.photos as PhotosState.Shown).photos
    val host = PlainPhotos()
    val dock = PageDock().apply { tabs = 90.dp }
    compose.setContent {
      val work = rememberCoroutineScope()
      if (host.selection == null) host.selection = Selection(work, shown.source, null)
      CompositionLocalProvider(LocalPageDock provides dock) {
        Window { PlaceScreen(place, host, { shownAt += it }, { backs++ }) }
      }
    }
    compose.runOnIdle { host.selection!!.set(shown.snapshot, 0..1, true) }
    compose.onNodeWithTag("view-in-map").assertDoesNotExist()
    assertTrue(dock.selecting)
    compose.onNodeWithTag("stop-selecting").performClick()
    compose.onNodeWithTag("view-in-map").assertExists()
    assertTrue(!dock.selecting && host.selection!!.state.value.isEmpty)
    assertEquals(0, backs)
  }

  @Test
  fun `a place has its photos, its name and its map, and a photo opens among them`() {
    compose.setContent { Place() }
    compose.onNodeWithText("Berlin").assertExists()
    compose.onNodeWithText("40 items").assertExists()
    compose.onNodeWithTag("view-in-map").performClick()
    assertEquals(listOf(berlin), shownAt)
    compose.waitForIdle()
    compose.onAllNodesWithTag("photo")[2].performClick()
    assertEquals(RowKey(0, 38) to TimelineScope.Place("Berlin"), photos.single().let { it.first.row to it.second })
  }

  @Test
  fun `a place stands over the dock, which has its Years, Months and All while it has photos`() {
    val dock = PageDock().apply { tabs = 90.dp; row = 60.dp }
    place = PlaceState("Berlin")
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Place() } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
    assertNull(dock.grouping)
    place = PlaceState("Berlin", shown(40), berlin, server)
    compose.waitForIdle()
    assertNotNull(dock.grouping)
    compose.onAllNodesWithTag("grouping:All").assertCountEquals(0)
  }

  @Test
  fun `nothing leads to a map that is not known or turned off`() {
    place = PlaceState("Berlin", shown(40), null, server)
    compose.setContent { Place() }
    compose.onAllNodesWithTag("view-in-map").assertCountEquals(0)
    place = PlaceState("Berlin", shown(40), berlin, MapServer(isOff = true))
    compose.waitForIdle()
    compose.onAllNodesWithTag("view-in-map").assertCountEquals(0)
  }

  @Test
  fun `a place without photos, one that is read, and one that cannot be`() {
    place = PlaceState("Berlin")
    compose.setContent { Place() }
    compose.onNodeWithTag("photos-loading").assertExists()
    place = PlaceState("Berlin", shown(0))
    compose.waitForIdle()
    compose.onNodeWithTag("photos-empty").assertExists()
    compose.onAllNodesWithText("0 items").assertCountEquals(0)
    var retried = 0
    place = PlaceState("Berlin", PhotosState.Failed { retried++ })
    compose.waitForIdle()
    compose.onNodeWithTag("photos-failed").assertExists()
    compose.onNodeWithTag("photos-failed-retry").performClick()
    assertEquals(1, retried)
  }

  @Test
  fun `Years and Months are the page's own, and survive the process`() {
    val restored = StateRestorationTester(compose)
    restored.setContent { Place() }
    compose.onNodeWithTag("grouping:All").assertIsSelected()
    compose.onNodeWithTag("grouping:Months").performClick()
    restored.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("grouping:Months").assertIsSelected()
    assertTrue(photos.isEmpty())
  }
}
