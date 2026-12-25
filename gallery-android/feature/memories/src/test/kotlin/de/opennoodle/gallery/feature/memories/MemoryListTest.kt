package de.opennoodle.gallery.feature.memories

import androidx.compose.runtime.CompositionLocalProvider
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
import de.opennoodle.gallery.core.api.RecapList
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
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
  private val search = ListSearch()

  private fun show(all: MemoryPage = MemoryPage(), saved: MemoryPage = MemoryPage(), restore: Boolean = false, online: Boolean = true, dock: PageDock? = null): StateRestorationTester? {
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
        CompositionLocalProvider(LocalPageDock provides dock) { MemoryListPage(world.memories, world.stage, { backs++ }, search = search) }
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
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    show(dock = dock)
    assertTrue(dock.wanted)
  }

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
  fun `a search finds memories by the title a card shows, and looks through the pages not read yet`() {
    val birthday = memory("b", facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice"))
    val lots = (0 until 300).map { memory("m$it", day = LocalDate.of(2025, 10, 7).minusDays(it.toLong())) }
    show(MemoryPage(lots + birthday, hasMore = true))
    // Before anything is laid out the page counts as at its end, and asks once by itself.
    world.memories.asked.clear()
    search.follow(SearchedList.Memories)
    compose.waitForIdle()
    assertEquals("opened, nothing changes yet", emptyList<String>(), world.memories.asked.toList())
    search.set(ListQuery("alice"))
    compose.waitForIdle()
    card("b").assertIsDisplayed()
    assertTrue(!shows("memory:${id("m0")}"))
    assertEquals(listOf("more false"), world.memories.asked.toList())
    card("b").performClick()
    compose.waitForIdle()
    assertEquals("it plays among those found", 0 to 1, world.stage.play!!.let { it.at to it.memories.size })
  }

  @Test
  fun `a search that finds no memory says so once all are read`() {
    show(MemoryPage(many))
    search.follow(SearchedList.Memories)
    search.set(ListQuery("xyz"))
    compose.waitForIdle()
    assertTrue(shows("memories-none"))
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

  // The recaps above them

  private val years = RecapList(listOf(RecapList.Year(2025, 1302, shot("y25")), RecapList.Year(2024, 1, shot("y24"))), 5_120)

  @Test
  fun `the recaps are above the memories, and each opens`() {
    show(MemoryPage(many))
    assertEquals(listOf("list"), world.recaps.asked.toList())
    assertTrue("there are none yet", !shows("recap-shelf"))
    world.recaps.list.value = years
    compose.waitForIdle()
    compose.onNodeWithTag("recap:all-time").assertIsDisplayed().assertContentDescriptionEquals("All time, 5,120 photos")
    compose.onNodeWithTag("recap:2024").assertContentDescriptionEquals("2024, 1 photo")
    compose.onNodeWithTag("recap:2025").performClick()
    assertEquals(2025, world.stage.recap!!.year)
    compose.runOnIdle { world.stage.closed(world.stage.recap!!) }
    compose.onNodeWithTag("recap:all-time").performClick()
    assertEquals(null, world.stage.recap!!.year)
  }

  @Test
  fun `a memory below the recaps still opens at its own place, and is found again`() {
    show(MemoryPage(many))
    world.recaps.list.value = years
    compose.waitForIdle()
    card("m2").performClick()
    compose.waitForIdle()
    assertEquals(2, world.stage.play!!.at)
    val cards = world.stage.play!!.cards!!
    assertNotNull(cards.rectOf(id("m2")))
  }

  @Test
  fun `the saved ones have no recaps, and a viewer without memories still does`() {
    show(MemoryPage(emptyList()), MemoryPage(listOf(memory("s", saved = true))))
    world.recaps.list.value = years
    compose.waitForIdle()
    assertTrue(shows("recap-shelf") && shows("memories-empty"))
    compose.onNodeWithTag("memories-saved").performClick()
    compose.waitForIdle()
    assertTrue(!shows("recap-shelf"))
  }

  @Test
  fun `they step aside for what a search finds, and come back after it`() {
    show(MemoryPage(many))
    world.recaps.list.value = years
    search.follow(SearchedList.Memories)
    compose.waitForIdle()
    assertTrue("opened, nothing changes yet", shows("recap-shelf"))
    search.set(ListQuery("xyz"))
    compose.waitForIdle()
    assertTrue(!shows("recap-shelf") && shows("memories-none"))
    search.set(ListQuery(""))
    compose.waitForIdle()
    assertTrue(shows("recap-shelf"))
  }

  @Test
  fun `they are asked for once there is a server`() {
    show(MemoryPage(many), online = false)
    assertEquals(emptyList<String>(), world.recaps.asked.toList())
    world.online.value = true
    compose.waitForIdle()
    assertEquals(listOf("list"), world.recaps.asked.toList())
  }

  @Test
  fun `back leaves it`() {
    show()
    compose.onNodeWithTag("back").performClick()
    compose.waitForIdle()
    assertEquals(1, backs)
  }
}
