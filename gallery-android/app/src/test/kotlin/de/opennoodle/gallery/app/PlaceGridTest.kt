package de.opennoodle.gallery.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.collections.GridPage
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.places.ShownPhotos
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The photos of a place and below the map are in the timeline's grid, and a tap opens the viewer among them. */
@RunWith(AndroidJUnit4::class)
class PlaceGridTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val snapshot = IndexSnapshot(1, 3, null, longArrayOf(1, 2, 3), IntArray(3) { 20_000 }, IntArray(3), IntArray(3), intArrayOf(0))

  private inner class Source(override val scope: TimelineScope) : TimelineSource {
    val asked = ArrayList<RowKey>()
    override val capabilities = emptySet<TimelineCapability>()
    override val state = MutableStateFlow<TimelineState>(TimelineState.Ready(snapshot))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = emptyList<AssetDetails>().also { asked += rows }
    override fun refresh() = Unit
  }

  private val opened = ArrayList<Pair<TimelineScope, RowKey>>()
  private val drawn = ArrayList<GridPage>()
  private val host = PlaceTimelineGrid(PhotoGrid { page, _ -> drawn += page }) { scope, row -> opened += scope to row }
  private var photos by mutableStateOf<ShownPhotos?>(null)

  private fun show(source: Source) {
    photos = ShownPhotos(source.scope, snapshot, source)
    compose.waitForIdle()
  }

  @Test
  fun `a place's photos open among them, and none can be selected`() {
    val place = Source(TimelineScope.Place("Berlin"))
    compose.setContent { photos?.let { host.Photos(it, rememberOverviewState(), 24.dp, Modifier) } }
    show(place)
    val page = drawn.last()
    assertSame(place, page.source)
    assertSame(snapshot, page.snapshot)
    assertNull("nothing is selected there yet", page.selection)
    compose.runOnIdle { page.onOpen(RowKey(0, 2)) }
    assertEquals(listOf(place.scope to RowKey(0, 2)), opened)
  }

  @Test
  fun `a map that moves stays one list, with the photos of where it is`() {
    val first = Source(TimelineScope.Map(GeoBounds(0.0, 0.0, 10.0, 10.0)))
    val next = Source(TimelineScope.Map(GeoBounds(20.0, 0.0, 30.0, 10.0)))
    compose.setContent { photos?.let { host.Photos(it, rememberOverviewState(), 24.dp, Modifier) } }
    show(first)
    val before = drawn.last().source
    show(next)
    val page = drawn.last()
    assertSame("the grid keeps its pictures", before, page.source)
    assertEquals("and its list", first.scope, page.source.scope)
    runBlocking { page.source.details(listOf(RowKey(0, 3))) }
    assertEquals(emptyList<RowKey>() to listOf(RowKey(0, 3)), first.asked to next.asked)
    compose.runOnIdle { page.onOpen(RowKey(0, 1)) }
    assertEquals(next.scope to RowKey(0, 1), opened.single())
  }
}
