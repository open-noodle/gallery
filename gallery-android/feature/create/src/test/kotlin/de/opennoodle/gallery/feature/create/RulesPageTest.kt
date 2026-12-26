package de.opennoodle.gallery.feature.create

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class RulesPageTest {
  @get:Rule val compose = createComposeRule()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val fixed = CreationRule(id(1), CreationRecipe(CreationWhen.Trip), fixedKey = "trip_collage")
  private val own = CreationRule(id(2), CreationRecipe(CreationWhen.Words, words = "Flowers", look = CreationLook.Candy), "Garden")
  private val ports = FakeCreations(scope).apply {
    ruleList = listOf(fixed, own)
    persons = listOf(Person(PersonRef(id(5)), "Ada"), Person(PersonRef(id(6)), "Rex", isPet = true), Person(PersonRef(id(8)), ""))
  }
  private lateinit var backs: BackOrder

  @After fun close() = scope.cancel()

  private fun show(): StateRestorationTester {
    val restoring = StateRestorationTester(compose)
    restoring.setContent {
      Window {
        backs = LocalBackOrder.current
        RulesPage(ports) {}
      }
    }
    waitFor { "rules" in ports.said }
    compose.waitForIdle()
    return restoring
  }

  private fun waitFor(what: () -> Boolean) = compose.waitUntil(20_000, what)
  private fun row(rule: Int) = compose.onNodeWithTag("creation-rule:${id(rule)}")
  private fun switch(rule: Int) = compose.onNodeWithTag("creation-rule-switch:${id(rule)}")
  private fun at(tag: String) = compose.onNodeWithTag(tag)

  private fun pick(part: String, choice: String) {
    at("creation-rule-$part").performScrollTo().performClick()
    compose.waitForIdle()
    at("choice:$choice").performClick()
    compose.waitForIdle()
  }

  private fun back() {
    assertTrue(backs.isWaited)
    compose.runOnIdle { runBlocking { backs.go(emptyFlow()) } }
    compose.waitForIdle()
  }

  @Test
  fun `the switches turn rules on and off`() {
    show()
    row(1).assertIsOn().performClick().assertIsOff()
    waitFor { "turn 1 false" in ports.said }
    switch(2).assertIsOn().performClick()
    waitFor { "turn 2 false" in ports.said }
    compose.waitForIdle()
    switch(2).assertIsOff()
    at("creation-rule-page").assertDoesNotExist()
    at("creation-rules-off").assertDoesNotExist()
  }

  @Test
  fun `without memories it says that nothing is suggested`() {
    ports.hasMemories.value = false
    show()
    at("creation-rules-off").assertIsDisplayed()
  }

  @Test
  fun `a server that is away has no rules to add to`() {
    ports.refuses = AppError.Offline
    show()
    at("creation-rules-problem").assertIsDisplayed()
    at("creation-rule-new").assertIsNotEnabled()
  }

  @Test
  fun `a new rule says what it needs, and is saved under what it waits for`() {
    show()
    at("creation-rule-new").performClick()
    at("creation-rule-save").performScrollTo().assertIsEnabled()
    pick("when", "words")
    at("creation-rule-save").performScrollTo().assertIsNotEnabled()
    at("creation-rule-words").performScrollTo().performTextInput("Snow")
    waitFor { "preview words Snow - collage none" in ports.said }
    pick("look", "noir")
    at("creation-rule-look").assertTextContains("Noir")
    at("creation-rule-save").performScrollTo().performClick()
    waitFor { "add Snow" in ports.said }
    compose.waitForIdle()
    at("creation-rules-page").assertIsDisplayed()
    row(9).assertTextContains("Snow")
    assertEquals("another look asks for nothing again", 1, ports.said.count { it.startsWith("preview words Snow") })
  }

  @Test
  fun `only somebody or a place is compared with then, and only what the server makes is offered`() {
    ports.ruleList += listOf(CreationMake.Strip, CreationMake.ThenAndNow).mapIndexed { k, make ->
      CreationRule(id(20 + k), CreationRecipe(CreationWhen.Person, make = make), fixedKey = make.id)
    }
    show()
    at("creation-rule-new").performClick()
    at("creation-rule-make").performScrollTo().performClick()
    compose.waitForIdle()
    at("choice:${CreationMake.Strip.id}").assertExists()
    at("choice:${CreationMake.ThenAndNow.id}").assertDoesNotExist()
    at("choice:${CreationMake.Film.id}").assertDoesNotExist()
  }

  @Test
  fun `a rule about a person`() {
    show()
    at("creation-rule-new").performClick()
    pick("when", "person")
    compose.onNodeWithText("New photos of one person or pet").assertExists()
    at("creation-rule-person").performScrollTo().performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Ada").assertIsDisplayed()
    at("creation-people-search").performTextInput("re")
    compose.waitForIdle()
    compose.onNodeWithText("Ada").assertDoesNotExist()
    at("creation-person:${id(6)}").performClick()
    compose.waitForIdle()
    at("creation-rule-person").performScrollTo().assertTextContains("Rex")
    at("creation-rule-save").performScrollTo().performClick()
    waitFor { "add Rex" in ports.said }
  }

  @Test
  fun `back leaves one step at a time`() {
    show()
    at("creation-rule-new").performClick()
    pick("when", "person")
    at("creation-rule-person").performScrollTo().performClick()
    compose.waitForIdle()
    at("creation-people").assertIsDisplayed()
    back()
    at("creation-rule-page").assertIsDisplayed()
    back()
    at("creation-rules-page").assertIsDisplayed()
    assertFalse("then the page itself", backs.isWaited)
  }

  @Test
  fun `one's own is changed, or deleted after a question`() {
    show()
    row(2).performClick()
    at("creation-rule-name").performScrollTo().assertTextContains("Garden")
    ports.refuses = AppError.Offline
    at("creation-rule-save").performScrollTo().performClick()
    waitFor { "change Garden" in ports.said }
    compose.waitForIdle()
    at("creation-rule-problem").performScrollTo().assertIsDisplayed()
    ports.refuses = null
    at("creation-rule-delete").performScrollTo().performClick()
    compose.onNodeWithText("Delete the rule “Garden”?").assertIsDisplayed()
    at("confirm").performClick()
    waitFor { "delete 2" in ports.said }
    compose.waitForIdle()
    at("creation-rules-page").assertIsDisplayed()
    row(2).assertDoesNotExist()
    row(1).assertExists()
  }

  @Test
  fun `a half-written rule is there after the process ended`() {
    val restoring = show()
    at("creation-rule-new").performClick()
    pick("when", "words")
    at("creation-rule-words").performScrollTo().performTextInput("Snow")
    restoring.emulateSavedInstanceStateRestore()
    at("creation-rule-page").assertIsDisplayed()
    at("creation-rule-words").performScrollTo().assertTextContains("Snow")
  }
}
