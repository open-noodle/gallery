package de.opennoodle.gallery.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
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
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.collections.GridPage
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.people.PersonGridPhotos
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A person's photos are in the timeline's grid, as an album's, and a tap opens the viewer among them. */
@RunWith(AndroidJUnit4::class)
class PersonGridTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val snapshot = IndexSnapshot(1, 3, null, longArrayOf(1, 2, 3), IntArray(3) { 20_000 }, IntArray(3), IntArray(3), intArrayOf(0))
  private val scope = TimelineScope.Person(RemoteId(1, 1))

  private val source = object : TimelineSource {
    override val scope: TimelineScope = this@PersonGridTest.scope
    override val capabilities = emptySet<TimelineCapability>()
    override val state = MutableStateFlow<TimelineState>(TimelineState.Ready(snapshot))
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  @Test
  fun `a person's photos are drawn by the timeline's grid, and a tap opens the viewer among them`() {
    var drawn: GridPage? = null
    val grid = PhotoGrid { page, header ->
      drawn = page
      header()
    }
    val opened = ArrayList<Pair<TimelineScope, RowKey>>()
    val person = PersonTimelineGrid(grid) { scope, row -> opened += scope to row }
    compose.setContent {
      Box { person.Photos(PersonGridPhotos(snapshot, "anna", { emptyList() }, scope, source), {}, 24.dp, {}, Modifier) }
    }
    compose.waitForIdle()
    val page = drawn!!
    assertEquals(source, page.source)
    assertEquals(snapshot, page.snapshot)
    assertNull("nothing is selected on a person's page yet", page.selection)
    compose.runOnIdle { page.onOpen(RowKey(0, 2)) }
    assertEquals(listOf(scope to RowKey(0, 2)), opened)
  }

  @Test
  fun `its Years, Months and All stand in the dock, leave with the page, and the bar says the name in Months`() {
    val dock = PageDock()
    var isThere by mutableStateOf(true)
    var drawn: GridPage? = null
    var isGone: Boolean? = null
    val person = PersonTimelineGrid(PhotoGrid { page, _ -> drawn = page }) { _, _ -> }
    compose.setContent {
      CompositionLocalProvider(LocalPageDock provides dock) {
        if (isThere) person.Photos(PersonGridPhotos(snapshot, "anna", { emptyList() }, scope, source), {}, 24.dp, { isGone = it }, Modifier)
      }
    }
    compose.waitForIdle()
    assertSame(drawn!!.overview, dock.grouping)
    assertEquals(false, isGone)
    compose.runOnIdle { dock.grouping!!.choose(Grouping.Months) }
    compose.waitForIdle()
    assertEquals(true, isGone)
    isThere = false
    compose.waitForIdle()
    assertNull(dock.grouping)
  }
}
