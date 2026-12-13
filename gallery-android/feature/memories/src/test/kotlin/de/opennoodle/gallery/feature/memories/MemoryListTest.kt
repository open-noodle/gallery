package de.opennoodle.gallery.feature.memories

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.core.model.AppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/** `memory_list_page_test.dart`, and the page's states. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class MemoryListTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var world: World
  private var backs = 0

  private fun show(all: MemoryPage = MemoryPage(), saved: MemoryPage = MemoryPage(), restore: Boolean = false, online: Boolean = true): StateRestorationTester? {
    val tester = if (restore) StateRestorationTester(compose) else null
    val content: @androidx.compose.runtime.Composable () -> Unit = {
      Window {
        val scope = rememberCoroutineScope()
        world = remember {
          World(scope).also {
            it.memories.pages.getValue(false).value = all
            it.memories.pages.getValue(true).value = saved
            it.online.value = online
          }
        }
        MemoryListPage(world.memories, world.stage, { backs++ })
      }
    }
    if (tester != null) tester.setContent(content) else compose.setContent(content)
    compose.waitForIdle()
    return tester
  }

  private fun card(name: String) = compose.onNodeWithTag("memory:${id(name)}")
  private fun shows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
  private val many = (0 until 60).map { memory("m$it", day = LocalDate.of(2025, 10, 7).minusDays(it.toLong())) }

  @Test
  fun `each day is its date, a birthday its person, a rule its title`() {
    val rule = memory("rule", facts = MemoryFacts(MemoryKind.Rule, rule = "month_recap", title = "September 2025"))
    show(MemoryPage(listOf(many[0], many[1], memory("b", facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice")), rule)))
    card("m0").assertContentDescriptionEquals("Memory, October 7, 2025, 3 photos")
    card("m1").assertContentDescriptionEquals("Memory, October 6, 2025, 3 photos")
    card("b").assertContentDescriptionEquals("Memory, Alice's birthday, 3 photos")
    card("rule").assertContentDescriptionEquals("Memory, September 2025, 3 photos")
  }

  @Test
  fun `one opens at its place, with the others beside it`() {
    show(MemoryPage(many))
    card("m2").performClick()
    compose.waitForIdle()
    assertEquals(2 to 60, world.stage.play!!.let { it.at to it.memories.size })
    assertNotNull(world.stage.play!!.cards!!.rectOf(id("m2")))
  }

  @Test
  fun `the saved ones are a choice, which the page keeps`() {
    val tester = show(MemoryPage(many.take(2)), MemoryPage(listOf(memory("s", saved = true))), restore = true)!!
    compose.onNodeWithTag("memories-saved").assertIsOff().performClick()
    compose.waitForIdle()
    card("s").assertIsDisplayed()
    assertTrue(!shows("memory:${id("m0")}"))
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    compose.onNodeWithTag("memories-saved").assertIsOn().performClick()
    compose.waitForIdle()
    card("m0").assertIsDisplayed()
  }

  @Test
  fun `the next page is got before the end is reached, and only with a server`() {
    show(MemoryPage(many, hasMore = true), online = false)
    compose.onNode(hasScrollToIndexAction()).performScrollToIndex(55)
    compose.waitForIdle()
    assertEquals(emptyList<String>(), world.memories.asked.toList())
    world.online.value = true
    compose.waitForIdle()
    assertEquals(listOf("more false"), world.memories.asked.toList())
    world.memories.pages.getValue(false).value = MemoryPage(many, hasMore = true, error = AppError.Unreachable)
    compose.waitForIdle()
    compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
    compose.onNodeWithTag("memories-more-retry").performClick()
    compose.waitForIdle()
    assertEquals(listOf("more false", "more false"), world.memories.asked.toList())
  }

  @Test
  fun `not known yet, none, none saved, and not to be had are told apart`() {
    show(saved = MemoryPage(emptyList()))
    assertTrue(shows("memories-loading"))
    world.memories.pages.getValue(false).value = MemoryPage(emptyList())
    compose.waitForIdle()
    assertTrue(shows("memories-empty"))
    world.memories.pages.getValue(false).value = MemoryPage(emptyList(), isLocal = true, error = AppError.Unreachable)
    compose.waitForIdle()
    assertTrue(shows("memories-missing"))
    compose.onNodeWithTag("memories-retry").performClick()
    compose.waitForIdle()
    assertEquals(listOf("refresh false"), world.memories.asked.toList())
    compose.onNodeWithTag("memories-saved").performClick()
    compose.waitForIdle()
    assertTrue(shows("memories-empty"))
  }

  @Test
  fun `without the server the viewer's own are shown, and that they are`() {
    show(MemoryPage(many.take(3), isLocal = true, error = AppError.Unreachable), online = false)
    assertTrue(shows("memories-local") && shows("offline"))
    card("m0").assertIsDisplayed()
    world.online.value = true
    world.memories.pages.getValue(false).value = MemoryPage(many.take(3))
    compose.waitForIdle()
    assertTrue(!shows("memories-local") && !shows("offline"))
  }

  @Test
  fun `back leaves it`() {
    show()
    compose.onNodeWithTag("back").performClick()
    compose.waitForIdle()
    assertEquals(1, backs)
  }
}
