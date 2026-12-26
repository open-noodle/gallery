package de.opennoodle.gallery.feature.memories

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapPage
import de.opennoodle.gallery.core.api.RecapPeriod
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.shell.BackGesture
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A recap over everything, with the clock in the test's hands. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w500dp-h1000dp-mdpi")
class RecapPlayerTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var world: World
  private lateinit var view: View
  private lateinit var scope: CoroutineScope
  private val order = BackOrder()
  private val covers = ArrayList<Boolean>()
  private var covered by mutableStateOf(false)
  private val recap = Recap(2025, listOf(RecapPage.Cover, RecapPage.Count, RecapPage.Poster), count = 1302, periods = (1..12).map { RecapPeriod(it, it, shot("m$it")) })

  private fun show(known: Recap? = recap, language: String = "en", waits: CompletableDeferred<Unit>? = null) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      Window(policy = MotionPolicy.Full, language = language) {
        scope = rememberCoroutineScope()
        view = LocalView.current
        world = remember { World(scope).also { it.recaps.known = known; it.recaps.waits = waits } }
        CompositionLocalProvider(LocalBackOrder provides order) {
          Box(Modifier.fillMaxSize()) { MemoryPlayer(world.stage, covered = covered) { covers += it } }
        }
      }
    }
    compose.mainClock.advanceTimeByFrame()
    compose.runOnIdle { world.stage.openRecap() }
    pass(600)
  }

  private fun pass(ms: Long) {
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  private fun shows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
  private fun sees(page: RecapPage) = shows("recap-page:${page.wire}")
  private val player get() = compose.onNodeWithTag("recap-player")
  private fun tap(x: Float) {
    player.performTouchInput {
      down(Offset(width * x, height * .5f))
      advanceEventTime(40)
      up()
    }
    pass(32)
  }

  @Test
  fun `one page after another, and the last one stays`() {
    show()
    assertTrue(sees(RecapPage.Cover) && covers.last() && view.keepScreenOn)
    compose.onNodeWithTag("recap-page:cover").assertTextContains("Your 2025")
    pass(5_000)
    assertTrue(sees(RecapPage.Count))
    pass(5_100)
    assertTrue(sees(RecapPage.Poster) && !shows("recap-pause"))
    pass(20_000)
    assertTrue(sees(RecapPage.Poster) && !view.keepScreenOn)
  }

  @Test
  fun `a tap turns the page, back from where reading begins`() {
    show()
    tap(.8f)
    assertTrue(sees(RecapPage.Count))
    tap(.1f)
    assertTrue(sees(RecapPage.Cover))
  }

  @Test
  fun `where people read from the right, back is on the right`() {
    show(language = "ar")
    tap(.1f)
    assertTrue(sees(RecapPage.Count))
    tap(.9f)
    assertTrue(sees(RecapPage.Cover))
  }

  @Test
  fun `a finger that stays holds it, and is no tap`() {
    show()
    player.performTouchInput { down(center) }
    pass(20_000)
    player.performTouchInput { up() }
    pass(32)
    assertTrue(sees(RecapPage.Cover))
    pass(5_100)
    assertTrue(sees(RecapPage.Count))
  }

  @Test
  fun `it stands still when it is paused, or something lies over it`() {
    show()
    compose.onNodeWithTag("recap-pause").assertContentDescriptionEquals("Pause").performClick()
    pass(20_000)
    assertTrue(sees(RecapPage.Cover) && !view.keepScreenOn)
    compose.onNodeWithTag("recap-pause").assertContentDescriptionEquals("Play").performClick()
    covered = true
    pass(20_000)
    assertTrue(sees(RecapPage.Cover))
    covered = false
    pass(5_200)
    assertTrue(sees(RecapPage.Count))
  }

  @Test
  fun `pulled down far enough it goes, and not when it is let go before`() {
    show()
    player.performTouchInput { swipe(Offset(width * .5f, height * .3f), Offset(width * .5f, height * .36f), 300) }
    pass(900)
    assertNotNull(world.stage.recap)
    assertTrue("a pull is no tap", sees(RecapPage.Cover) && covers.last())
    player.performTouchInput { swipe(Offset(width * .5f, height * .3f), Offset(width * .5f, height * .7f), 300) }
    pass(900)
    assertNull(world.stage.recap)
    assertFalse(covers.last())
    assertEquals("its large pictures go", 1, world.pictures.closings)
  }

  @Test
  fun `back, the cross and a key all close it`() {
    show()
    val ways = listOf(
      { compose.runOnIdle { scope.launch { order.go(flow { emit(BackGesture(.5f)) }) } }; Unit },
      { compose.onNodeWithTag("recap-close").performClick(); Unit },
      { player.performKeyInput { pressKey(Key.Escape) } },
    )
    for ((k, way) in ways.withIndex()) {
      if (k > 0) {
        compose.runOnIdle { world.stage.openRecap() }
        pass(600)
      }
      way()
      pass(900)
      assertNull("way $k", world.stage.recap)
    }
  }

  @Test
  fun `keys and a screen reader turn the pages`() {
    show()
    player.performKeyInput { pressKey(Key.DirectionRight) }
    pass(32)
    assertTrue(sees(RecapPage.Count))
    player.performKeyInput { pressKey(Key.DirectionLeft) }
    pass(32)
    assertTrue(sees(RecapPage.Cover))
    val actions = compose.onNodeWithTag("recap-page:cover").fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(listOf("Next", "Previous", "Pause", "Close"), actions.map { it.label })
    compose.runOnIdle { actions.first().action() }
    pass(32)
    assertTrue(sees(RecapPage.Count))
  }

  @Test
  fun `one that cannot be had says so, and is asked for again`() {
    show(known = null)
    compose.onNodeWithTag("recap-failed").assertIsDisplayed()
    compose.runOnIdle { world.recaps.known = recap }
    compose.onNodeWithTag("recap-retry").performClick()
    pass(200)
    assertTrue(sees(RecapPage.Cover))
    assertEquals(listOf("2025", "2025"), world.recaps.asked.toList())
  }

  /** A server so new that this app knows none of its pages. */
  @Test
  fun `one without a page is none`() {
    show(known = Recap(2025))
    assertTrue(shows("recap-failed"))
    assertEquals(listOf("2025"), world.recaps.asked.toList())
  }

  @Test
  fun `while it is counted it can be left`() {
    show(waits = CompletableDeferred())
    assertTrue(shows("recap-loading"))
    compose.onNodeWithTag("recap-close").performClick()
    pass(600)
    assertNull(world.stage.recap)
  }

  @Test
  fun `the last page is handed on as a picture, and where that fails it says so`() {
    show()
    tap(.8f)
    tap(.8f)
    compose.onNodeWithTag("recap-save").performClick()
    compose.waitUntil(10_000) { compose.mainClock.advanceTimeByFrame(); world.recaps.shared.isNotEmpty() }
    assertEquals("recap-2025.jpg" to 1080, world.recaps.shared.single().let { it.first to it.second.width })
    assertFalse(shows("toast"))
    world.recaps.shares = false
    pass(100)
    compose.onNodeWithTag("recap-save").performClick()
    compose.waitUntil(10_000) { compose.mainClock.advanceTimeByFrame(); shows("toast") }
    assertEquals(2, world.recaps.shared.size)
  }

  @Test
  fun `it is said to be seen once its pages are there, and only once`() {
    show(known = null)
    assertEquals(emptyList<String>(), world.memories.changed)
    compose.runOnIdle { world.recaps.known = recap }
    compose.onNodeWithTag("recap-retry").performClick()
    pass(200)
    assertEquals(listOf("seen"), world.memories.changed)
    compose.onNodeWithTag("recap-close").performClick()
    pass(900)
    compose.runOnIdle { world.stage.open(listOf(yearRecap(seen = true)), 0, null) }
    pass(600)
    assertEquals(listOf("seen"), world.memories.changed)
  }

  @Test
  fun `the heart saves it, and goes back where the server does not`() {
    show()
    val heart = compose.onNodeWithTag("recap-favorite")
    heart.assertContentDescriptionEquals("Favorite").performClick()
    pass(100)
    heart.assertContentDescriptionEquals("Unfavorite")
    assertFalse(shows("toast"))
    world.memories.refusal = AppError.Unreachable
    heart.performClick()
    compose.waitUntil(10_000) { compose.mainClock.advanceTimeByFrame(); shows("toast") }
    heart.assertContentDescriptionEquals("Unfavorite")
    assertEquals(listOf("seen", "saved true", "saved false"), world.memories.changed)
    assertTrue("a press of it is no tap on the page", sees(RecapPage.Cover))
  }

  @Test
  fun `it comes back at its page after the process ended, and what was closed stays closed`() {
    lateinit var stage: MemoryStage
    compose.mainClock.autoAdvance = false
    val tester = StateRestorationTester(compose)
    tester.setContent {
      Window(policy = MotionPolicy.Full) {
        stage = rememberMemoryStage("session") { World(it).apply { recaps.known = recap }.stage }
        MemoryPlayer(stage)
      }
    }
    compose.mainClock.advanceTimeByFrame()
    compose.runOnIdle { stage.openRecap(2024) }
    pass(600)
    tap(.8f)
    assertTrue(sees(RecapPage.Count))
    tester.emulateSavedInstanceStateRestore()
    pass(600)
    assertEquals(2024, stage.recap!!.year)
    assertTrue(sees(RecapPage.Count))
    compose.runOnIdle { stage.closed(stage.recap!!) }
    tester.emulateSavedInstanceStateRestore()
    pass(600)
    assertNull(stage.recap)
  }

  @Test
  fun `a memory and a recap are never open together`() {
    show()
    compose.runOnIdle {
      assertFalse(world.stage.open(listOf(memory("one")), 0, null))
      world.stage.openRecap(2024)
      assertEquals(2025, world.stage.recap!!.year)
    }
    // A link or a widget leads to its memory all the same.
    world.memories.known = listOf(memory("one"))
    compose.runOnIdle { world.stage.openLink(id("one")) }
    pass(100)
    assertNull(world.stage.recap)
    assertNotNull(world.stage.play)
  }
}
