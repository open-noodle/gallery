package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.width
import de.opennoodle.gallery.core.model.collections.CardDensity
import org.junit.Assert.assertTrue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.feature.collections.NoPictures
import de.opennoodle.gallery.feature.collections.Window
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.feature.collections.space
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import androidx.compose.ui.test.assertIsSelected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `spaces_page_test.dart`, `space_card_test.dart`, `collection_sort_button_test.dart`, appendix A rows of slice 18. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class SpacesScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val host = TabHost(Tab.Spaces, DockFold(1f)).apply {
    room = ShellRoom(96.dp, 120.dp)
    isShown = true
  }
  private var state by mutableStateOf(
    SpacesState(
      listOf(space("Family", SpaceRole.Owner, newPhotos = 12, lastContributor = "Anna"), space("Club", SpaceRole.Viewer), space("Work", SpaceRole.Editor)),
      SpaceSortMode.Name, context = context(),
    ),
  )
  private val opened = ArrayList<RemoteId>()
  private val sorted = ArrayList<SpaceSortMode>()
  private val deleted = ArrayList<Space>()
  private val sizes = ArrayList<CardDensity>()
  private var creates = 0

  private val actions = object : SpacesActions {
    override fun open(space: RemoteId) {
      opened += space
    }
    override fun sort(mode: SpaceSortMode) {
      sorted += mode
    }
    override suspend fun refresh() = Unit
    override fun create() {
      creates++
    }
    override suspend fun edit(space: Space, name: String, description: String, color: String?): String? = null
    override fun delete(space: Space) {
      deleted += space
    }
    override fun density(to: CardDensity) {
      sizes += to
      state = SpacesState(state.spaces, state.sort, state.reverse, state.context, density = to)
    }
  }

  /** The list's search, as App holds it: the field at the bottom writes it (search spec 4.7). */
  private val search = ListSearch()

  private fun show() = compose.setContent {
    Window(size = de.opennoodle.gallery.feature.collections.Tablet) {
      // The bar's buttons over the page, as the shell shows them.
      Column {
        Row { host.actions?.invoke(this) }
        SpacesScreen(state, NoPictures, host, actions, search = search)
      }
    }
  }

  @Test
  fun `a card says what is new and who added it, and opens`() {
    show()
    compose.onNodeWithText("Anna added 12 new").assertIsDisplayed()
    compose.onAllNodesWithTag("new-dot", useUnmergedTree = true).assertCountEquals(1)
    compose.onNodeWithTag("space:${id("Club")}").performClick()
    assertEquals(listOf(id("Club")), opened)
  }

  @Test
  fun `a viewer gets no menu on a card, a writer edits, an owner also deletes`() {
    show()
    assertNull(compose.onNodeWithTag("space:${id("Club")}").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
    assertEquals(listOf("Edit Space"), compose.onNodeWithTag("space:${id("Work")}").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label })
    compose.onNodeWithTag("space:${id("Family")}").performTouchInput { longClick() }
    compose.onNodeWithTag("card-delete").performClick()
    compose.onNodeWithTag("confirm").performClick()
    assertEquals(listOf("Family"), deleted.map { it.name })
    assertEquals(emptyList<RemoteId>(), opened)
  }

  @Test
  fun `a long press on a viewer's card neither opens a menu nor the space`() {
    show()
    compose.onNodeWithTag("space:${id("Club")}").performTouchInput { longClick() }
    compose.onAllNodesWithTag("card-edit").assertCountEquals(0)
    assertEquals(emptyList<RemoteId>(), opened)
  }

  @Test
  fun `search counts what it finds, and says when nothing, with Clear that keeps it open`() {
    show()
    compose.onNodeWithText("3 spaces").assertIsDisplayed()
    compose.onAllNodesWithTag("spaces-filter").assertCountEquals(0)
    compose.runOnIdle {
      search.follow(SearchedList.Spaces)
      search.set(ListQuery("fam"))
    }
    compose.onNodeWithText("1 of 3 · matches \"fam\"").assertIsDisplayed()
    compose.runOnIdle { search.set(ListQuery("famzz")) }
    compose.onNodeWithTag("spaces-none").assertIsDisplayed()
    compose.onNodeWithTag("spaces-clear").performClick()
    compose.onNodeWithText("3 spaces").assertIsDisplayed()
    assertEquals(ListQuery(), search.open.value?.query)
  }

  @Test
  fun `while searching the filter row narrows it, the count says of how many, and ending the search resets it`() {
    show()
    compose.runOnIdle { search.follow(SearchedList.Spaces) }
    compose.onNodeWithTag("spaces-filter:Mine").performClick()
    compose.onNodeWithText("1 of 3").assertIsDisplayed()
    compose.onAllNodesWithTag("space:${id("Club")}").assertCountEquals(0)
    compose.runOnIdle { search.follow(null) }
    compose.onAllNodesWithTag("spaces-filter").assertCountEquals(0)
    compose.onNodeWithText("3 spaces").assertIsDisplayed()
    compose.runOnIdle { search.follow(SearchedList.Spaces) }
    compose.onNodeWithTag("spaces-filter:All").assertIsSelected()
  }

  @Test
  fun `sorting is chosen from the menu`() {
    show()
    compose.onNodeWithTag("spaces-sort").performClick()
    compose.onNodeWithTag("choice:spaces-sort:Members").performClick()
    assertEquals(listOf(SpaceSortMode.Members), sorted)
  }

  @Test
  fun `the order is in the options at the top, beside the plus, and the count has its line`() {
    show()
    val options = compose.onNodeWithTag("spaces-sort").getBoundsInRoot()
    val count = compose.onNodeWithTag("spaces-count").getBoundsInRoot()
    assertTrue("options above the count", options.bottom <= count.top)
    compose.onNodeWithTag("spaces-count").assertIsDisplayed()
  }

  @Test
  fun `no spaces is a note that offers one, offline too but there it waits`() {
    state = SpacesState(emptyList(), context = context())
    show()
    compose.onNodeWithTag("empty-create").performClick()
    assertEquals(1, creates)
    state = SpacesState(emptyList(), context = context(online = false))
    compose.onNodeWithTag("empty-create").performClick()
    assertEquals(1, creates)
  }

  @Test
  fun `when the server's part cannot be read, what was synced shows, marked`() {
    state = SpacesState(state.spaces, context = context(), serverError = de.opennoodle.gallery.core.model.AppError.Unreachable)
    show()
    compose.onNodeWithTag("offline").assertIsDisplayed()
    compose.onAllNodesWithTag("space:${id("Family")}").assertCountEquals(1)
  }

  @Test
  fun `while nothing is read, or the first sync runs, the cards' shape`() {
    state = SpacesState(null, context = context())
    show()
    compose.onNodeWithTag("spaces-loading").assertIsDisplayed()
  }

  @Test
  fun `pinched together the cards get smaller and say less, and the choice is kept`() {
    show()
    val wide = compose.onNodeWithTag("space:${id("Family")}").getBoundsInRoot().width
    compose.onNodeWithTag("spaces").performTouchInput { pinch(center - Offset(250f, 0f), center - Offset(20f, 0f), center + Offset(250f, 0f), center + Offset(20f, 0f), 400) }
    compose.waitForIdle()
    assertEquals(listOf(CardDensity.Medium), sizes)
    assertTrue(compose.onNodeWithTag("space:${id("Family")}").getBoundsInRoot().width < wide)
    // Who is in it is no longer drawn; it is still said.
    compose.onAllNodesWithTag("member-faces", useUnmergedTree = true).assertCountEquals(0)
    val said = compose.onNodeWithTag("space:${id("Family")}").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
    assertTrue(said, said.contains("Family") && said.contains("Anna added 12 new") && said.contains("1 member"))
  }

  @Test
  fun `small cards show only the name, on one line`() {
    state = SpacesState(state.spaces, SpaceSortMode.Name, context = context(), density = CardDensity.Small)
    show()
    compose.onAllNodesWithText("Anna added 12 new", useUnmergedTree = true).assertCountEquals(0)
    compose.onAllNodesWithTag("space-name", useUnmergedTree = true).assertCountEquals(3)
    compose.onAllNodesWithTag("new-dot", useUnmergedTree = true).assertCountEquals(1)
  }

  @Test
  fun `the size is chosen in the sort sheet too`() {
    show()
    compose.onNodeWithTag("spaces-sort").performClick()
    compose.onNodeWithTag("card-density:Large").assertIsSelected()
    compose.onNodeWithTag("card-density:Small").performClick()
    assertEquals(listOf(CardDensity.Small), sizes)
  }
}
