package de.opennoodle.gallery.feature.memories

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class MemoryStageTest {
  @get:Rule val compose = createComposeRule()

  private val all = (0 until 5).map { memory("m$it") }

  @Test
  fun `what is open comes back after the process ended, at its photo`() {
    val known = FakeMemories().also { it.known = all }
    lateinit var stage: MemoryStage
    val tester = StateRestorationTester(compose)
    tester.setContent { stage = rememberMemoryStage("session") { World(it).let { w -> MemoryStage(it, known, w.pictures, w.clips, w.actions, w.online) } } }
    compose.runOnIdle {
      stage.open(all, 1, OneCard())
      stage.play!!.at = 2
      stage.play!!.now!!.at = 1
    }
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    val play = stage.play!!
    assertEquals(listOf(5, 2, 1), listOf(play.memories.size, play.at, play.photo))
    assertNull("the cards are others now", play.cards)
    compose.runOnIdle { stage.closed(play) }
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertNull("what was closed stays closed", stage.play)
  }

  @Test
  fun `one that is gone since does not come back, and the end does`() {
    val known = FakeMemories().also { it.known = all.take(2) }
    lateinit var stage: MemoryStage
    val tester = StateRestorationTester(compose)
    tester.setContent { stage = rememberMemoryStage("session") { World(it).let { w -> MemoryStage(it, known, w.pictures, w.clips, w.actions, w.online) } } }
    compose.runOnIdle { stage.open(all, 3, null) }
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertNull(stage.play)
    compose.runOnIdle {
      stage.open(all.take(2), 0, null)
      stage.play!!.at = 2
    }
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertTrue(stage.play!!.isAtEnd)
  }

  @Test
  fun `the switch for collages counts from the next memory that is opened`() {
    var isOn = false
    val scope = CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
    val stage = World(scope).run { MemoryStage(scope, memories, pictures, clips, actions, online, isCollage = { isOn }) }
    fun largest(): Int {
      stage.open(listOf(collage()), 0, null)
      val play = stage.play!!
      play.fit(.46)
      stage.closed(play)
      return play.now!!.slides.maxOf { it.shots.size }
    }
    assertEquals(1, largest())
    isOn = true
    assertEquals(3, largest())
  }

  @Test
  fun `nothing of one session is in another`() {
    var session by mutableIntStateOf(1)
    lateinit var stage: MemoryStage
    compose.setContent { stage = rememberMemoryStage(session) { World(it).stage } }
    compose.runOnIdle { stage.open(all, 0, null) }
    session = 2
    compose.waitForIdle()
    assertNull(stage.play)
  }

  @Test
  fun `what is kept is small, however many there are`() {
    val stage = World(CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).stage
    val many = (0 until 900).map { memory("m$it") }
    stage.open(many, 500, null)
    val saved = stage.save()!!
    assertTrue(saved.size <= 102)
    val again = World(CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).also { it.memories.known = many }.stage
    again.restore(saved)
    kotlinx.coroutines.runBlocking { again.reopen() }
    assertEquals(id("m500"), again.play!!.card.id)
  }

  @Test
  fun `today's memories pass over the recap, a link to it opens it, and without its pages it plays its photos`() = stage { world ->
    world.memories.lane.value = listOf(yearRecap()) + all
    world.stage.follow(null)
    assertEquals(id("m0"), world.stage.play!!.card.id)
    world.stage.follow(yearRecap().id)
    assertNull(world.stage.play)
    assertEquals(2025, world.stage.recap!!.year)
    val without = MemoryStage(this, world.memories, world.pictures, world.clips, world.actions, world.online)
    assertTrue(without.open(listOf(yearRecap()), 0, null))
    assertEquals(1, without.play!!.memories.size)
  }

  private fun stage(block: suspend TestScope.(World) -> Unit) = runTest(StandardTestDispatcher()) { block(World(this)) }

  @Test
  fun `a link opens what was synced, and one that is not here says so`() = stage { world ->
    world.memories.known = all
    world.stage.follow(id("m2"))
    assertEquals(listOf(id("m2")), world.stage.play!!.memories.map { it.id })
    world.stage.follow(id("m3"))
    assertEquals("the later one", id("m3"), world.stage.play!!.card.id)
    world.stage.closed(world.stage.play!!)
    world.memories.lane.value = listOf(memory("shared"))
    world.stage.follow(id("shared"))
    assertEquals("a widget may show one of today's lane", id("shared"), world.stage.play!!.card.id)
    world.stage.closed(world.stage.play!!)
    world.stage.follow(id("of somebody else"))
    assertNull(world.stage.play)
    assertTrue(world.stage.isMissing)
  }

  @Test
  fun `a link without one opens today's, once they are known`() = stage { world ->
    val job = launch { world.stage.follow(null) }
    runCurrent()
    assertNull(world.stage.play)
    assertFalse(world.stage.isMissing)
    world.memories.lane.value = all
    runCurrent()
    assertEquals(5 to 0, world.stage.play!!.let { it.memories.size to it.at })
    job.join()
    world.stage.closed(world.stage.play!!)
    world.memories.lane.value = null
    launch { world.stage.follow(null) }
    advanceTimeBy(7_000)
    runCurrent()
    assertTrue("nothing is waited for for ever", world.stage.isMissing)
  }
}
