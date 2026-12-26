package de.opennoodle.gallery.feature.memories

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The lane, which the Photos grid pins above its first photo. `memory_lane.widget.dart`, `main_timeline_memory_lane_test.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class MemoryLaneTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var world: World
  private lateinit var scope: CoroutineScope

  private fun show(size: DpSize = Phone, language: String = "en", lane: List<Memory>? = null, extras: MemoryExtras? = null) {
    compose.setContent {
      Window(size, language = language) {
        scope = rememberCoroutineScope()
        world = remember { World(scope).also { it.memories.lane.value = lane } }
        Column(Modifier.fillMaxSize()) {
          CompositionLocalProvider(LocalMemoryExtras provides extras) { MemoryLane(world.memories, world.stage) }
          Box(Modifier.fillMaxSize().testTag("below"))
        }
      }
    }
    compose.waitForIdle()
  }

  private val many = (1..8).map { memory("m$it") }
  private fun card(name: String) = compose.onNodeWithTag("memory:${id(name)}")

  @Test
  fun `without memories, or before anything is known, there is nothing and no gap`() {
    show()
    compose.onNodeWithTag("below").assertTopPositionInRootIsEqualTo(0.dp)
    world.memories.lane.value = emptyList()
    compose.waitForIdle()
    compose.onNodeWithTag("below").assertTopPositionInRootIsEqualTo(0.dp)
    world.memories.lane.value = many
    compose.waitForIdle()
    compose.onNodeWithTag("memory-lane").assertHeightIsAtLeast(224.dp)
    world.memories.lane.value = emptyList()
    compose.waitForIdle()
    compose.onAllNodesWithTag("memory-lane").fetchSemanticsNodes().let { assertEquals(0, it.size) }
    compose.onNodeWithTag("below").assertTopPositionInRootIsEqualTo(0.dp)
  }

  @Test
  fun `each says what it is, and opens at it`() {
    show(lane = many)
    card("m1").assertContentDescriptionEquals("Memory, 3 years ago, June 1, 2021, 3 photos")
    card("m2").performClick()
    compose.waitForIdle()
    val play = world.stage.play!!
    assertEquals(many, play.memories)
    assertEquals(1, play.at)
    assertNotNull("it flies out of its card", play.cards!!.rectOf(id("m2")))
  }

  @Test
  fun `its first photo is on its way before the finger is up`() {
    show(lane = many)
    card("m1").performTouchInput { down(center) }
    compose.mainClock.advanceTimeBy(200)
    compose.waitForIdle()
    assertEquals(listOf(id("m1 1")), world.pictures.full.toList())
    card("m1").performTouchInput { cancel() }
  }

  @Test
  fun `a saved one says so, and a birthday is one`() {
    show(lane = listOf(memory("s", saved = true), memory("b", facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice"))))
    card("s").assertContentDescriptionEquals("Memory, 3 years ago, June 1, 2021, 3 photos, Saved")
    card("b").assertContentDescriptionEquals("Memory, Alice's birthday, 3 photos")
  }

  @Test
  fun `one that cannot be seen has no place, and is brought into view`() {
    show(lane = many)
    card("m1").performClick()
    compose.waitForIdle()
    val cards = world.stage.play!!.cards!!
    assertNull(cards.rectOf(id("m8")))
    compose.onNodeWithTag("memory-lane").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertNull(cards.rectOf(id("m1")))
    compose.runOnIdle { scope.launch { cards.reveal(id("m8")) } }
    compose.waitForIdle()
    assertNotNull(cards.rectOf(id("m8")))
  }

  @Test
  fun `right to left the first is at the right`() {
    show(language = "ar", lane = many)
    assertTrue(card("m1").getUnclippedBoundsInRoot().left > card("m2").getUnclippedBoundsInRoot().left)
  }

  @Test
  @Config(qualifiers = "w915dp-h412dp-land-mdpi")
  fun `lying, a phone leaves room for photos`() {
    show(PhoneLying, lane = many)
    val lying = card("m1").getUnclippedBoundsInRoot()
    assertTrue(lying.bottom - lying.top < 200.dp)
  }

  @Test
  @Config(qualifiers = "w800dp-h1280dp-mdpi")
  fun `larger on a tablet`() {
    show(Tablet, lane = many)
    card("m1").assertHeightIsAtLeast(290.dp)
  }

  @Test
  fun `suggestions come after the memories, and alone where there are none`() {
    val extras = SomeExtras(extra("Collage"))
    show(lane = many.take(1), extras = extras)
    val suggested = compose.onNodeWithTag("memory-extra:${id("Collage")}")
    suggested.assertContentDescriptionEquals("Collage, A trip that just ended")
    assertTrue(suggested.getUnclippedBoundsInRoot().left > card("m1").getUnclippedBoundsInRoot().right)
    suggested.performClick()
    compose.waitForIdle()
    assertEquals(listOf(id("Collage")), extras.opened)
    assertNull("it is no memory", world.stage.play)
    world.memories.lane.value = emptyList()
    compose.waitForIdle()
    suggested.assertHeightIsAtLeast(224.dp)
    extras.all = emptyList()
    compose.waitForIdle()
    compose.onNodeWithTag("below").assertTopPositionInRootIsEqualTo(0.dp)
  }
}
