package de.opennoodle.gallery.feature.actions

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h900dp-mdpi")
class SelectionBarTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @After
  fun end() = scope.cancel()

  private fun show(stage: Stage): Stage {
    compose.setContent {
      Themed {
        scheme = androidx.compose.material3.MaterialTheme.colorScheme
        Box(Modifier.fillMaxSize().testTag("page")) { SelectionActionsLayer(stage.actions, bottom = androidx.compose.ui.unit.Dp(80f)) }
      }
    }
    return stage
  }

  private fun stage(vararg photos: Photo, surface: Surface = Surface.Photos(), online: Boolean = true) =
    Stage(scope, photos.toList(), surface, context(online = online))

  private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

  private lateinit var scheme: androidx.compose.material3.ColorScheme

  /** The colour of the words inside [tag]. */
  private fun ink(tag: String): androidx.compose.ui.graphics.Color {
    val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
    compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(tag)), useUnmergedTree = true)
      .fetchSemanticsNodes().first { androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult in it.config }
      .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(results)
    return results.single().layoutInput.style.color
  }
  private fun text(text: String) = compose.onNodeWithText(text, substring = true, useUnmergedTree = true)

  /**
   * Given App lends a Search to selection bars (search spec 4.5, 11.1 B2), then every bar has it and a tap asks for it; without it there
   * is none. While the page is searched its own bar gives way to the one the search draws above its field. What the bar offers is
   * what typing lists, those offline keeps from running marked.
   */
  @Test
  fun `the bar has the search's item, gives way while searched, and offers typing its actions`() {
    var searched = 0
    var shown by androidx.compose.runtime.mutableStateOf(true)
    val stage = stage(Photo(), Photo())
    compose.setContent {
      Themed {
        androidx.compose.runtime.CompositionLocalProvider(LocalSelectionSearch provides { searched += 1 }) {
          Box(Modifier.fillMaxSize()) { SelectionActionsLayer(stage.actions, bottom = androidx.compose.ui.unit.Dp(80f), showBar = shown) }
        }
      }
    }
    node("selection-search").assert(hasContentDescription("Search")).performClick()
    compose.runOnIdle { assertEquals(1, searched) }
    compose.runOnIdle { shown = false }
    compose.onAllNodesWithTag("selection-bar").assertCountEquals(0)
    val offered = stage.actions.offeredNow()
    assertTrue(offered.any { it.action == AssetAction.Share && !it.offline })
    assertTrue(offered.any { it.action == AssetAction.Delete && it.removes })
  }

  /** The bar's buttons, left to right. */
  private fun barOrder(): List<String> = compose.onAllNodes(
    androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("selection-bar")).and(
      SemanticsMatcher("an action") { node -> node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.let { it.startsWith("action:") || it == "selection-search" } == true },
    ),
    useUnmergedTree = true,
  ).fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }.map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] }

  private fun bar(photos: List<Photo>, capabilities: Set<de.opennoodle.gallery.core.model.Capability>): List<String> {
    val stage = Stage(scope, photos, Surface.Photos(), context(capabilities = capabilities), mapOf(AssetAction.AddTo to ActionHandler { _, _ -> }))
    compose.setContent {
      Themed {
        androidx.compose.runtime.CompositionLocalProvider(LocalSelectionSearch provides { }) {
          Box(Modifier.fillMaxSize()) { SelectionActionsLayer(stage.actions, bottom = androidx.compose.ui.unit.Dp(80f)) }
        }
      }
    }
    return barOrder()
  }

  private val everybody = listOf("action:${AssetAction.Share}", "action:${AssetAction.AddTo}", "selection-search")

  /**
   * Given photos of others on a server where favorites are the owner's (no favorite, no trash for them), when the bar shows, then
   * Share, Add to and Search keep the places they have for the viewer's own photos, and what only some photos take follows them: the
   * slot under the thumb does not turn into another action (owner, 2026-12-06).
   */
  @Test
  fun `what everybody may do keeps its place, and what only owners may do follows`() {
    val ownersFavorites = de.opennoodle.gallery.core.model.Capability.entries.toSet() - de.opennoodle.gallery.core.model.Capability.ViewerFavorites
    assertEquals(everybody + "action:more", bar(listOf(Photo(owner = OTHER)), ownersFavorites))
  }

  @Test
  fun `the viewer's own add their owner's actions after what everybody may do`() {
    assertEquals(
      everybody + listOf("action:${AssetAction.Favorite}", "action:${AssetAction.Delete}", "action:more"),
      bar(listOf(Photo()), de.opennoodle.gallery.core.model.Capability.entries.toSet()),
    )
  }

  @Test
  fun `without the search's item lent there is none`() {
    show(stage(Photo()))
    compose.onAllNodesWithTag("selection-search").assertCountEquals(0)
  }

  @Test
  fun `the bar says how many, names its buttons, and clears`() {
    val stage = show(stage(Photo(), Photo(owner = OTHER), Photo()))
    node("clear-selection").assert(hasContentDescription("3 selected"))
    node("action:${AssetAction.Share}").assert(hasContentDescription("Share"))
    node("action:${AssetAction.Favorite}").assert(hasContentDescription("Favorite"))
    node("action:${AssetAction.Delete}").assert(hasContentDescription("Trash"))
    node("clear-selection").performClick()
    assertTrue(stage.selection.state.value.isEmpty)
    compose.onAllNodesWithTag("selection-bar").assertCountEquals(0)
  }

  @Test
  fun `the sheet has every action by its name`() {
    show(stage(Photo(), Photo()))
    node("action:more").performClick()
    for (name in listOf("Download", "Stack", "Archive")) text(name).assertIsDisplayed()
    assertEquals("what removes is red", scheme.error, ink("sheet:${AssetAction.Delete}"))
    assertNotEquals(scheme.error, ink("sheet:${AssetAction.Archive}"))
    val first = compose.onNodeWithTag("sheet:${AssetAction.Share}").fetchSemanticsNode().boundsInRoot
    val trash = compose.onNodeWithTag("sheet:${AssetAction.Delete}").fetchSemanticsNode().boundsInRoot
    assertTrue("trash last in its group: $first, $trash", first.bottom <= trash.top)
  }

  @Test
  fun `archive says what it did and takes it back`() {
    val stage = show(stage(Photo(), Photo()))
    node("action:more").performClick()
    node("sheet:${AssetAction.Archive}").performClick()
    text("2 added to Archive").assertIsDisplayed()
    text("Undo").performClick()
    assertEquals(Mutation.Unarchive(listOf(remoteOf(0), remoteOf(1))), stage.mutations.started.last())
  }

  @Test
  fun `the trash says that the copy on this phone stays, before and after`() {
    val stage = show(stage(Photo(device = true), Photo()))
    node("action:${AssetAction.Delete}").performClick()
    text("2 photos go to the trash on your server. The copy on this phone stays.").assertIsDisplayed()
    assertEquals("the verb removes: red", scheme.error, ink("confirm"))
    node("confirm").performClick()
    assertTrue((stage.mutations.started.single() as Mutation.Trash).deviceCopies.isEmpty())
    text("The copy on this phone stays.").assertIsDisplayed()
  }

  @Test
  fun `deleting for good never says the phone's copy goes`() {
    show(stage(Photo(trashed = true, device = true), surface = Surface.Trash))
    node("action:${AssetAction.Delete}").performClick()
    text("1 photo is deleted from your server for good. This cannot be undone. The copy on this phone stays.").assertIsDisplayed()
    compose.onAllNodesWithTag("confirm").assertCountEquals(1)
    assertEquals("the verb removes: red", scheme.error, ink("confirm"))
    compose.onNodeWithText("from your device", substring = true).assertDoesNotExist()
  }

  @Test
  fun `a failure is said with its reason`() {
    val stage = stage(Photo(), Photo())
    stage.mutations.fails = mapOf(remoteOf(1) to AppError.Forbidden)
    show(stage)
    node("action:${AssetAction.Favorite}").performClick()
    text("1 added to Favorites. 1 photo could not be changed. Your server did not allow it.").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w320dp-h640dp-mdpi")
  fun `a long reason is said whole on a narrow phone`() {
    val why = "This photo is in the album \"A rather long album name from the summer trip\", which is linked to this space. Remove it from the album instead."
    val stage = stage(Photo())
    stage.mutations.fails = mapOf(remoteOf(0) to AppError.Validation(why))
    show(stage)
    node("action:${AssetAction.Favorite}").performClick()
    val layout = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
    text(why).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
    assertFalse(layout.single().hasVisualOverflow)
    assertTrue(layout.single().lineCount > 2)
  }

  @Test
  fun `offline, what needs the server is dimmed and says why`() {
    show(stage(Photo(), online = false))
    node("offline-note").assertIsDisplayed()
    node("action:${AssetAction.Favorite}").assertIsNotEnabled().assert(hasStateDescription("Offline"))
  }

  @Test
  fun `a long press on share asks which copy`() {
    val stage = show(stage(Photo()))
    node("action:${AssetAction.Share}").performTouchInput { longClick() }
    node("choice:${ShareQuality.Preview}").performClick()
    assertEquals(ShareQuality.Preview, stage.transfers.shared.single().second)
  }

  @Test
  fun `preparing a share can be cancelled`() {
    val stage = stage(Photo())
    stage.transfers.shareHangs = true
    show(stage)
    node("action:${AssetAction.Share}").performClick()
    text("50%").assertIsDisplayed()
    node("cancel").performClick()
    compose.onAllNodesWithTag("preparing").assertCountEquals(0)
    assertFalse(stage.selection.state.value.isEmpty)
  }

  @Test
  fun `a question open when the process ended is asked again`() {
    val restoration = StateRestorationTester(compose)
    var stage = stage(Photo(device = true))
    restoration.setContent { Themed { Box(Modifier.fillMaxSize()) { SelectionActionsLayer(stage.actions, androidx.compose.ui.unit.Dp(80f)) } } }
    node("action:${AssetAction.Delete}").performClick()
    stage = stage(Photo(device = true))
    restoration.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    node("confirm").assertIsEnabled()
    assertTrue(stage.actions.asked.value is Question.Trash)
  }

  @Test
  fun `the count says what a tap on it does`() {
    show(stage(Photo()))
    node("clear-selection").assert(SemanticsMatcher("closes") { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == "Close" })
  }
}
