package de.opennoodle.gallery.feature.places

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.ui.map.MarkerIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Places as a widget of the Collections page (#1425): the map small; a map strip over the top places large and extra large. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PlacesWidgetsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val engine = FakeEngine()
  private val server = MapServer("https://x/l", "https://x/d")
  private val glance = PlacesGlance(CoroutineScope(Job() + Dispatchers.Unconfined), FakeCollections(), FakeSettings(), Dispatchers.Unconfined)
  private val index = MarkerIndex(markers(GeoPoint(52.5, 13.4), GeoPoint(48.8, 2.3), GeoPoint(47.4, 8.5)))
  private val places = listOf("Berlin", "Lyon", "Paris", "Rome", "Zürich", "Oslo", "Wien").map { place(it) }
  private val opened = ArrayList<String>()
  private var maps = 0
  private var lists = 0

  /** The places whose rows lie inside the widget, [height] tall. */
  private fun inside(height: Int) = places.map { it.city }.filter { city ->
    compose.onAllNodesWithTag("place:$city").fetchSemanticsNodes().singleOrNull()?.let { it.boundsInRoot.bottom <= height } == true
  }

  private fun list(height: Int, state: PlacesState = PlacesState(places, GeoPoint(52.5, 13.4), server)) = compose.setContent {
    Window {
      Box(Modifier.size(360.dp, height.dp)) {
        PlacesListWidget(state, index, engine, pictures, glance, { lists++ }, { maps++ }) { opened += it }
      }
    }
  }

  /**
   * Given seven places and the room of a large widget, then the strip of the map is one button saying how many photos it shows and
   * opens the Map page, and under it as many places as fit, in the list's order, each a button with its name and count opening it.
   */
  @Test
  fun `large shows the map strip and the first places that fit, each a button`() {
    list(380)
    compose.onNodeWithTag("places-widget-map")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Map, 3 photos")))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
      .performClick()
    assertEquals(1, maps)
    // 380 less the heading (52), the strip (120) and its gap (10): three rows of 56.
    assertEquals(listOf("Berlin", "Lyon", "Paris"), inside(380))
    assertEquals(3, places.count { compose.onAllNodesWithTag("place:${it.city}").fetchSemanticsNodes().isNotEmpty() })
    compose.onNodeWithTag("place:Paris").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Paris, 12 items"))).performClick()
    assertEquals(listOf("Paris"), opened)
    compose.onNodeWithTag("places-map").performClick()
    assertEquals(2, maps)
  }

  /** Given the room of an extra large widget, then more places show than large. */
  @Test
  fun `extra large shows more places`() {
    list(640)
    assertEquals(7, inside(640).size)
  }

  /** Given two places in the room of an extra large widget, then the map takes the rest: the last row ends at the widget's bottom. */
  @Test
  fun `with few places the map takes the rest and no band is left`() {
    list(640, PlacesState(places.take(2), GeoPoint(52.5, 13.4), server))
    assertEquals(640f, compose.onNodeWithTag("place:Lyon").fetchSemanticsNode().boundsInRoot.bottom, .5f)
    assertEquals(640f - 8 - 2 * 56, compose.onNodeWithTag("places-widget-map").fetchSemanticsNode().boundsInRoot.bottom, .5f)
  }

  /** Given no places and no home, then the widget draws nothing, as the shelf does. */
  @Test
  fun `nothing without places`() {
    list(380, PlacesState(emptyList(), null, server))
    compose.onAllNodesWithTag("places-widget").fetchSemanticsNodes().let { assertEquals(0, it.size) }
  }
}
