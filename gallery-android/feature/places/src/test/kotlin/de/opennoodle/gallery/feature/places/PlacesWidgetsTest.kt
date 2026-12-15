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
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import de.opennoodle.gallery.core.api.Place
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

/** Places as a widget of the Collections page (#1425): the map small; a sideways grid of place cards, the most recent first, large and extra large. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PlacesWidgetsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val server = MapServer("https://x/l", "https://x/d")
  private val opened = ArrayList<String>()
  private var maps = 0
  private var lists = 0

  /** A place whose newest photo was taken [daysAgo] days ago. */
  private fun recent(city: String, daysAgo: Int, photos: Int = 12) = place(city, photos).let { p ->
    val c = p.cover
    Place(
      p.city, p.photos,
      de.opennoodle.gallery.core.api.AssetDetails(
        c.ref, c.owner, c.kind, c.name, 1_000_000_000_000L - daysAgo * 86_400_000L, c.localDateTime, c.width, c.height, c.durationMs, c.isFavorite, c.isEdited,
        c.motionVideo, c.isMotion, c.isAnimated, c.visibility, c.deletedAt, c.uploadedAt, c.stack, c.library, c.thumbHash, c.deviceVersion, c.orientation,
      ),
      p.at, p.country,
    )
  }

  // Taken most recently in Rome, then Oslo, Paris, Berlin, Lyon, Wien, Zürich.
  private val places = listOf(recent("Berlin", 30), recent("Lyon", 40), recent("Paris", 20), recent("Rome", 1), recent("Zürich", 90), recent("Oslo", 5), recent("Wien", 60))
  private val newestFirst = listOf("Rome", "Oslo", "Paris", "Berlin", "Lyon", "Wien", "Zürich")

  private fun grid(height: Int, rows: Int?, state: PlacesState = PlacesState(places, GeoPoint(52.5, 13.4), server)) = compose.setContent {
    Window {
      Box(Modifier.size(360.dp, height.dp)) {
        PlacesGridWidget(state, pictures, rows, { lists++ }, { maps++ }) { opened += it }
      }
    }
  }

  private fun cards() = compose.onAllNodes(SemanticsMatcher("a card") { it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("place:") == true })
    .fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag].removePrefix("place:") to it.boundsInRoot }

  /** Given seven places, then the most recent first: by the newest photo taken in each, then by name. */
  @Test
  fun `the places are in the order of their newest photo`() {
    assertEquals(newestFirst, PlacesGrid.recentFirst(places).map { it.city })
    val tied = listOf(recent("b", 3), recent("a", 3))
    assertEquals(listOf("a", "b"), PlacesGrid.recentFirst(tied).map { it.city })
  }

  /**
   * Given a large widget, then no map, and the place cards in two rows filling it, the most recent first down each column; each is a
   * button with its name and count, which opens its place.
   */
  @Test
  fun `large is two rows of place cards, the most recent first, each a button`() {
    grid(300, PlacesGrid.LARGE_ROWS)
    compose.onAllNodesWithTag("places-widget-map").fetchSemanticsNodes().let { assertEquals(0, it.size) }
    val shown = cards()
    assertEquals(2, shown.map { it.second.top }.distinct().size)
    assertEquals(300f, shown.maxOf { it.second.bottom }, .5f)
    assertEquals(newestFirst.take(shown.size), shown.sortedWith(compareBy({ it.second.left }, { it.second.top })).map { it.first })
    compose.onNodeWithTag("place:Paris").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Paris, 12 items")))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
    assertEquals(listOf("Paris"), opened)
  }

  /** Given an extra large widget, then as many rows as fill it, more than large's two. */
  @Test
  fun `extra large has the rows that fill it`() {
    grid(640, null)
    val shown = cards()
    assertEquals(PlacesGrid.rows(640 - 52.0).coerceAtLeast(3), shown.map { it.second.top }.distinct().size)
    assertEquals(640f, shown.maxOf { it.second.bottom }, .5f)
  }

  /** Given more places than fit, then the grid scrolls sideways to its end, where a card opens the Places page. */
  @Test
  fun `the grid scrolls sideways and ends with every place`() {
    grid(300, PlacesGrid.LARGE_ROWS)
    compose.onNodeWithTag("places-grid").performScrollToNode(hasTestTag("places-all"))
    compose.onNodeWithTag("places-all").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
    assertEquals(1, lists)
    compose.onNodeWithTag("places-map").performClick()
    assertEquals(1, maps)
  }

  /** Given no places and no home, then the widget draws nothing, as the shelf does. */
  @Test
  fun `nothing without places`() {
    grid(300, 2, PlacesState(emptyList(), null, server))
    compose.onAllNodesWithTag("places-widget").fetchSemanticsNodes().let { assertEquals(0, it.size) }
  }
}
