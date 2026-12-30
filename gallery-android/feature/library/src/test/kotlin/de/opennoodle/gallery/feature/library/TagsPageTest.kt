package de.opennoodle.gallery.feature.library

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.api.TagLists
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Library's tags and the Tags page (iOS `TagsModelTests`): the last list, the server's, and neither while tags are off. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class TagsPageTest {
  @get:Rule val compose = createComposeRule()

  private class Lists : TagLists, ServerList<List<TagEntry>> {
    override val state = MutableStateFlow(ServerListState<List<TagEntry>>())
    var refreshed = 0
    override suspend fun refresh(): AppError? = null.also { refreshed++ }
    override suspend fun loadMore(): AppError? = null
    override suspend fun patch(change: (List<TagEntry>) -> List<TagEntry>) = Unit
    override val all get() = this
    override fun photos(tag: String, ids: List<RemoteId>): ServerList<List<RemoteId>> = error("not asked")
  }

  private val lists = Lists()
  private val timelines = FakeTimelines()
  private val isOn = MutableStateFlow(true)
  private val model = TagsModel(CoroutineScope(Job() + Dispatchers.Unconfined), lists, timelines, isOn, Dispatchers.Unconfined)
  private val opened = ArrayList<Route>()
  private val search = ListSearch()
  private val trips = TagEntry("Trips", listOf(id("trips"), id("bens")), 3, RemoteId(1, 1))
  private val ski = TagEntry("Trips/Ski", listOf(id("ski")), 1, RemoteId(1, 9))
  private val work = TagEntry("Work", listOf(id("work")), 5)

  private fun show(path: String? = null) {
    compose.setContent { Window { TagsPage(model, path, DrawnPictures(), { opened += it }, {}, search) } }
    compose.waitForIdle()
  }

  private fun shown() = compose.onNodeWithTag("tag-list").onChildren().fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

  @Test
  fun `a tag leads to the tags under it or to its photos, and a level begins with all of its photos`() {
    lists.state.value = ServerListState(listOf(trips, ski, work))
    show()
    assertEquals(listOf("tag:Trips", "tag:Work"), shown())
    compose.onNodeWithText("3 items • 1 tag").assertIsDisplayed()
    compose.onNodeWithTag("tag:Trips").performClick()
    compose.onNodeWithTag("tag:Work").performClick()
    assertEquals(listOf(Route.Tags("Trips"), Route.Tag("Work", work.ids)), opened)
  }

  @Test
  fun `the level of a tag`() {
    lists.state.value = ServerListState(listOf(trips, ski, work))
    show("Trips")
    assertEquals(listOf("all-photos", "tag:Trips/Ski"), shown())
    compose.onNodeWithTag("all-photos").performClick()
    assertEquals(listOf<Route>(Route.Tag("Trips", trips.ids)), opened)
    search.follow(SearchedList.Tags("Trips"))
    search.set(ListQuery("ski"))
    compose.waitForIdle()
    assertEquals(listOf("tag:Trips/Ski"), shown())
    search.set(ListQuery("work"))
    compose.onNodeWithText("No results").assertIsDisplayed()
  }

  @Test
  fun `offline the last list stays, and with none it says so and asks again`() {
    lists.state.value = ServerListState(error = AppError.Unreachable)
    show()
    compose.onNodeWithTag("retry").performClick()
    assertEquals(1, lists.refreshed)
    lists.state.value = ServerListState(listOf(work), error = AppError.Unreachable)
    compose.waitForIdle()
    assertEquals(listOf("tag:Work"), shown())
  }

  @Test
  fun `the shelf shows the tags with the most photos, and nothing without tags or while they are off`() {
    lists.state.value = ServerListState(listOf(trips, ski, work))
    compose.setContent { Window { TagsShelf(model, DrawnPictures(), ShelfScope(false, emptyFlow()) { opened += it }) } }
    compose.waitForIdle()
    val tags = listOf("Trips", "Work").sortedBy { compose.onNodeWithTag("shelf-tag:$it").fetchSemanticsNode().positionInRoot.x }
    assertEquals(listOf("Work", "Trips"), tags)
    compose.onNodeWithTag("shelf-action:Tags").performClick()
    assertEquals(listOf<Route>(Route.Tags()), opened)
    isOn.value = false
    compose.waitForIdle()
    compose.onNodeWithTag("tags-shelf").assertDoesNotExist()
    isOn.value = true
    lists.state.value = ServerListState(emptyList())
    compose.waitForIdle()
    compose.onNodeWithTag("tags-shelf").assertDoesNotExist()
  }

  @Test
  fun `covers are the photos of this phone`() {
    timelines.open(TimelineScope.RemoteAssets(listOf(trips.cover!!, ski.cover!!)), 1)
    lists.state.value = ServerListState(listOf(trips, ski, work))
    show()
    assertNotNull(model.state.value.cover(trips))
    assertNull(model.state.value.cover(ski))
  }
}
