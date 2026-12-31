package de.opennoodle.gallery.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.offeredActions
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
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

  private val owner = RemoteId(1, 1)
  private fun index(vararg rows: Long): IndexSnapshot =
    IndexSnapshot(1, rows.size, null, rows, IntArray(rows.size) { 20_000 }, IntArray(rows.size), IntArray(rows.size), intArrayOf(0))

  private val snapshot = index(1, 2, 3)

  private inner class Source(override val scope: TimelineScope, visible: IndexSnapshot = snapshot) : TimelineSource {
    val asked = ArrayList<RowKey>()
    override val capabilities = emptySet<TimelineCapability>()
    override val state = MutableStateFlow<TimelineState>(TimelineState.Ready(visible))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> {
      asked += rows
      return rows.map { row ->
        AssetDetails(
          AssetRef(row, RemoteId(2, row.low)), owner, AssetKind.Image, "view.jpg", 0, 0, null, null, null, false, false, null, false, false, AssetVisibility.Timeline,
          null, null, null, null, null, null, 0,
        )
      }
    }
    override fun refresh() = Unit
  }

  private val opened = ArrayList<Pair<TimelineScope, RowKey>>()
  private val drawn = ArrayList<GridPage>()
  private val grid = PhotoGrid { page, _ -> drawn += page }
  private var photos by mutableStateOf<ShownPhotos?>(null)
  private var readOnly by mutableStateOf(false)

  @Composable
  private fun Photos(shown: ShownPhotos? = photos) {
    if (shown == null) return
    val host = rememberPlaceGrid(grid, shown, readOnly, null, null) { scope, row -> opened += scope to row }
    host.Photos(shown, rememberOverviewState(), 24.dp, Modifier)
  }

  private fun show(source: Source) {
    photos = ShownPhotos(source.scope, snapshot, source)
    compose.waitForIdle()
  }

  private fun selectTwo(page: GridPage) {
    val selection = checkNotNull(page.selection)
    compose.runOnIdle { selection.set(snapshot, 0..1, true) }
    compose.waitUntil(5_000) { selection.state.value.facts.size == 2 }
    val chosen = selection.state.value.facts
    val context = ActionContext(owner, Capabilities(Capability.entries.toSet(), true), Policy())
    val offered = offeredActions(chosen, Surface.of(page.source.scope), context)
    assertEquals(offeredActions(chosen, Surface.Photos(), context).map { it.first }, offered.map { it.first })
    for (action in listOf(AssetAction.Share, AssetAction.AddTo)) {
      val enabled = offered.single { it.first == action }.second as Eligibility.Enabled
      assertEquals(setOf(RemoteId(2, 1), RemoteId(2, 2)), enabled.targets.map { it.ref.remote }.toSet())
    }
  }

  @Test
  fun `a place's photos can be selected and open among them`() {
    val place = Source(TimelineScope.Place("Berlin"))
    compose.setContent { Photos() }
    show(place)
    val page = drawn.last()
    assertSame(place, page.source)
    assertSame(snapshot, page.snapshot)
    selectTwo(page)
    show(place)
    assertSame(page.selection, drawn.last().selection)
    compose.runOnIdle { readOnly = true }
    compose.waitForIdle()
    assertNull(drawn.last().selection)
    compose.runOnIdle { drawn.last().onOpen(RowKey(0, 2)) }
    assertEquals(listOf(place.scope to RowKey(0, 2)), opened)
    compose.runOnIdle { readOnly = false }
    compose.waitForIdle()
    assertEquals(0, drawn.last().selection!!.state.value.size)
  }

  private val landscape = GeoBounds(38.0, -11.0, 40.0, -7.0)

  private fun turnMap(scope: TimelineScope.Map, visible: IndexSnapshot = snapshot): GridPage {
    val portrait = TimelineScope.Map(GeoBounds(37.0, -10.0, 41.0, -8.0))
    var current = ShownPhotos(portrait, snapshot, Source(portrait))
    val restored = StateRestorationTester(compose)
    restored.setContent { Photos(remember { current }) }
    compose.waitForIdle()
    selectTwo(drawn.last())
    current = ShownPhotos(scope, visible, Source(scope, visible))
    restored.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    return drawn.last()
  }

  @Test
  fun `turning the phone keeps just the selected photos still in sight on the map`() {
    val page = turnMap(TimelineScope.Map(landscape), index(2, 3, 4))
    val selection = checkNotNull(page.selection)
    compose.waitUntil(5_000) { selection.state.value.isComplete }
    assertEquals(1, selection.state.value.size)
    assertEquals(RemoteId(2, 2), selection.state.value.facts.single().ref.remote)
  }

  @Test
  fun `a different map filter does not inherit the selection after a turn`() {
    val page = turnMap(TimelineScope.Map(landscape, MapFilter(partners = true)))
    assertEquals(0, page.selection!!.state.value.size)
  }

  @Test
  fun `a different place search does not inherit the selection after a turn`() {
    val page = turnMap(TimelineScope.Map(landscape, MapFilter(), setOf("Portugal")))
    assertEquals(0, page.selection!!.state.value.size)
  }

  @Test
  fun `a map that moves stays one list, with the photos of where it is`() {
    val first = Source(TimelineScope.Map(GeoBounds(0.0, 0.0, 10.0, 10.0)))
    val next = Source(TimelineScope.Map(GeoBounds(20.0, 0.0, 30.0, 10.0)))
    compose.setContent { Photos() }
    show(first)
    val before = drawn.last().source
    selectTwo(drawn.last())
    show(next)
    val page = drawn.last()
    assertEquals(0, page.selection!!.state.value.size)
    assertSame("the grid keeps its pictures", before, page.source)
    assertEquals("and its list", first.scope, page.source.scope)
    runBlocking { page.source.details(listOf(RowKey(0, 3))) }
    assertEquals(listOf(RowKey(0, 1), RowKey(0, 2)), first.asked)
    assertEquals(listOf(RowKey(0, 3)), next.asked)
    compose.runOnIdle { page.onOpen(RowKey(0, 1)) }
    assertEquals(next.scope to RowKey(0, 1), opened.single())
  }
}
