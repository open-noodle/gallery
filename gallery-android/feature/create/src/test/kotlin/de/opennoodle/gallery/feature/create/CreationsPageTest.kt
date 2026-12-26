package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class CreationsPageTest {
  @get:Rule val compose = createComposeRule()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val rule = CreationRule(id(7), CreationRecipe(CreationWhen.Pet), "Rex")
  private val ports = FakeCreations(scope).apply { ruleList = listOf(rule) }
  private val model = CreationsModel(ports)
  private val opened = ArrayList<Route>()
  private var isShown by mutableStateOf(true)

  @After fun close() = scope.cancel()

  private fun creation(number: Int, photos: Int = 1, rule: CreationRule? = this.rule) = Creation(
    id(number), rule, CreationWhen.Pet,
    CreationPicture(if (photos == 1) CreationMake.Styled else CreationMake.Collage, if (photos == 1) CreationLook.Noir else CreationLook.None, List(photos) { CreationPhoto(id(number * 10 + it), 2026) }),
  )

  private fun show(focus: RemoteId? = null) {
    compose.setContent { Window { if (isShown) Page(focus) } }
    compose.waitForIdle()
  }

  @Composable
  private fun Page(focus: RemoteId?) = CreationsPage(model, focus, { opened += it }, {})

  private fun waitFor(what: () -> Boolean) = compose.waitUntil(20_000, what)

  private fun state(number: Int) = model.items.find { it.id == id(number) }?.state

  @Test
  fun `each says what it is and why, and is saved`() {
    ports.list = listOf(creation(1))
    show()
    waitFor { model.isLoaded }
    compose.onNodeWithText("Noir").assertIsDisplayed()
    compose.onNodeWithText("Your rule “Rex”").assertIsDisplayed()
    compose.onNodeWithTag("creation-save").performClick()
    waitFor { (state(1) as? CreationsModel.State.Saved)?.photo != null }
    compose.onNodeWithText("It is in your photos, stacked with the original").assertIsDisplayed()
    compose.onNodeWithTag("creation-save").assertDoesNotExist()
    compose.onNodeWithTag("creation-view").performClick()
    assertEquals(listOf<Route>(Route.Asset(id(50))), opened)
  }

  @Test
  fun `a film opens in the film maker, and is answered once it was sent`() {
    val film = Creation(id(1), rule, CreationWhen.Trip, CreationPicture(CreationMake.Film, CreationLook.None, List(8) { CreationPhoto(id(10 + it), 2026, width = 400, height = 300) }, "Lisbon"))
    ports.list = listOf(film)
    show()
    waitFor { model.isLoaded }
    compose.onNodeWithTag("creation-save").assertDoesNotExist()
    compose.onNodeWithTag("creation-film").performClick()
    val route = opened.single() as Route.Film
    assertEquals(listOf(8, "Lisbon", id(1)), listOf(route.photos.size, route.title, route.suggestion))
    assertTrue("leaving the film maker leaves the suggestion", "saved 1 as -" !in ports.said && state(1) == CreationsModel.State.Open)
    model.filmed(id(1))
    waitFor { "saved 1 as -" in ports.said }
    compose.waitForIdle()
    compose.onNodeWithTag("creation-filmed").assertIsDisplayed()
    compose.onNodeWithTag("creation-film").assertDoesNotExist()
  }

  @Test
  fun `one that waits for the server says so, and has nothing to view yet`() {
    ports.list = listOf(creation(1))
    ports.outcome = CollageOutcome.Waiting
    show()
    waitFor { model.isLoaded }
    compose.onNodeWithTag("creation-save").performClick()
    waitFor { state(1) is CreationsModel.State.Saved }
    compose.onNodeWithText("It goes to your photos as soon as your server can be reached.").assertIsDisplayed()
    compose.onNodeWithTag("creation-view").assertDoesNotExist()
  }

  @Test
  fun `a save that failed is tried again`() {
    ports.list = listOf(creation(1))
    ports.saveFails = AppException(AppError.Quota)
    show()
    waitFor { model.isLoaded }
    compose.onNodeWithTag("creation-save").performClick()
    waitFor { state(1) == CreationsModel.State.Failed }
    compose.onNodeWithTag("creation-failed").assertIsDisplayed()
    ports.saveFails = null
    compose.onNodeWithTag("creation-save").performClick()
    waitFor { state(1) is CreationsModel.State.Saved }
    compose.onNodeWithTag("creation-failed").assertDoesNotExist()
  }

  @Test
  fun `not for me asks about the rule, and says that it is off`() {
    ports.list = listOf(creation(1))
    show()
    waitFor { model.isLoaded }
    compose.onNodeWithTag("creation-dismiss").performClick()
    compose.onNodeWithText("Hidden. Do you want more like this?").assertIsDisplayed()
    waitFor { "dismiss 1" in ports.said }
    compose.waitForIdle()
    ports.refuses = AppError.Offline
    // The server said yes to the first and is away for the second.
    compose.onNodeWithTag("creation-turn-off").performClick()
    waitFor { "turn 7 false" in ports.said }
    compose.waitForIdle()
    assertEquals(1, model.items.size)
    ports.refuses = null
    compose.onNodeWithTag("creation-turn-off").performClick()
    waitFor { model.items.isEmpty() }
    compose.onNodeWithTag("creations-empty-rules").assertIsDisplayed()
    waitFor { compose.onAllNodesWithText("The rule “Rex” is off").fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun `just this one goes, and the rule stays on`() {
    ports.list = listOf(creation(1), creation(2))
    show()
    waitFor { model.isLoaded }
    model.dismiss(id(1))
    waitFor { "dismiss 1" in ports.said }
    compose.onNodeWithTag("creation-just-this").performClick()
    compose.waitForIdle()
    assertEquals(listOf(id(2)), model.items.map { it.id })
    assertEquals(listOf("dismiss 1"), ports.said.toList())
  }

  @Test
  fun `it opens at the card that was tapped, also when nothing is here yet`() {
    ports.list = (1..8).map { creation(it, photos = 2) }
    show(focus = id(7))
    waitFor { model.isLoaded }
    compose.waitForIdle()
    compose.onNodeWithTag("creation:${id(7)}").assertIsDisplayed()
    compose.onNodeWithTag("creation:${id(1)}").assertDoesNotExist()
  }

  @Test
  fun `what was answered is gone when it opens again`() {
    ports.list = listOf(creation(1), creation(2))
    show()
    waitFor { model.isLoaded }
    model.dismiss(id(1))
    waitFor { "dismiss 1" in ports.said }
    compose.waitForIdle()
    compose.onNodeWithTag("creation:${id(1)}").assertIsDisplayed()
    ports.list = listOf(creation(2))
    isShown = false
    compose.waitForIdle()
    isShown = true
    compose.waitForIdle()
    waitFor { model.items.size == 1 }
    compose.onNodeWithTag("creations-list").performScrollToNode(hasTestTag("creation:${id(2)}"))
  }

  @Test
  fun `without any there is the way to the rules`() {
    show()
    waitFor { model.isLoaded }
    compose.onNodeWithText("Nothing new right now. When new photos fit one of your rules, a suggestion appears here overnight.").assertIsDisplayed()
    compose.onNodeWithTag("creations-empty-rules").performClick()
    compose.onNodeWithTag("creation-rules").performClick()
    assertEquals(listOf<Route>(Route.CreationRules, Route.CreationRules), opened)
  }

  @Test
  fun `a server that is away is no empty list`() {
    ports.listFails = AppError.Offline
    show()
    waitFor { model.problem != null }
    compose.onNodeWithText("Nothing new right now.", substring = true).assertDoesNotExist()
    compose.onNodeWithTag("empty").assertIsDisplayed()
    ports.listFails = null
    ports.list = listOf(creation(1))
    runBlocking { model.load() }
    assertTrue(model.problem == null)
    compose.waitForIdle()
    compose.onNodeWithTag("creation:${id(1)}").assertIsDisplayed()
  }
}
