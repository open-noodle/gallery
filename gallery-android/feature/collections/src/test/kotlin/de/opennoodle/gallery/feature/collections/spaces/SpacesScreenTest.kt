package de.opennoodle.gallery.feature.collections.spaces

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
  }

  private fun show() = compose.setContent { Window(size = de.opennoodle.gallery.feature.collections.Tablet) { SpacesScreen(state, NoPictures, host, actions) } }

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
  fun `search counts what it finds, and says when nothing`() {
    show()
    compose.onNodeWithText("3 spaces").assertIsDisplayed()
    compose.onNodeWithTag("spaces-query").performTextInput("fam")
    compose.onNodeWithText("1 of 3 · matches \"fam\"").assertIsDisplayed()
    compose.onNodeWithTag("spaces-query").performTextInput("zz")
    compose.onNodeWithTag("spaces-none").assertIsDisplayed()
  }

  @Test
  fun `sorting is chosen from the menu`() {
    show()
    compose.onNodeWithTag("spaces-sort").performClick()
    compose.onNodeWithTag("choice:spaces-sort:Members").performClick()
    assertEquals(listOf(SpaceSortMode.Members), sorted)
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
}
