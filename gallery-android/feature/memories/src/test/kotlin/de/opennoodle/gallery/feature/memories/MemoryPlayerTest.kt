package de.opennoodle.gallery.feature.memories

import android.graphics.RectF
import de.opennoodle.gallery.ui.motion.Haptic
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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.shell.BackGesture
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.music.RecapTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The player, with the clock in the test's hands. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w500dp-h1000dp-mdpi")
class MemoryPlayerTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var world: World
  private lateinit var view: View
  private lateinit var scope: CoroutineScope
  private val order = BackOrder()
  private val covers = ArrayList<Boolean>()
  private var covered by mutableStateOf(false)
  private val cards = OneCard()
  private var setUp: World.() -> Unit = {}

  /** One whose size is not known has a page of its own. */
  private fun alone(name: String, city: String? = null) = photo(name, width = null, height = null, city = city)

  private val one = memory("one", alone("a", city = "Lisbon"), alone("b"), alone("c"))
  private val two = memory("two", photo("d"), photo("e"), year = LocalDate.now().year - 5)

  private fun show(list: List<Memory> = listOf(one, two), at: Int = 0, from: MemoryCards? = cards, policy: MotionPolicy = MotionPolicy.Full, language: String = "en", settle: Boolean = true) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      Window(policy = policy, language = language) {
        scope = rememberCoroutineScope()
        view = LocalView.current
        world = remember { World(scope).apply(setUp) }
        CompositionLocalProvider(LocalBackOrder provides order) {
          Box(Modifier.fillMaxSize()) { MemoryPlayer(world.stage, covered = covered) { covers += it } }
        }
      }
    }
    compose.mainClock.advanceTimeByFrame()
    compose.runOnIdle { assertTrue(world.stage.open(list, at, from)) }
    if (settle) pass(900)
  }

  private fun pass(ms: Long) {
    // What was changed is told before time goes on.
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  private val player get() = compose.onNodeWithTag("memory-player")
  private val play get() = world.stage.play
  private val place get() = play?.let { it.at to it.photo }
  private fun tap(x: Float = .8f, y: Float = .5f) {
    player.performTouchInput {
      down(Offset(width * x, height * y))
      advanceEventTime(40)
      up()
    }
    pass(32)
  }

  private fun drag(from: Offset, to: Offset, ms: Long = 400) = player.performTouchInput { swipe(Offset(width * from.x, height * from.y), Offset(width * to.x, height * to.y), ms) }
  private fun custom(label: String) {
    val actions = player.fetchSemanticsNode().config[SemanticsActions.CustomActions]
    compose.runOnIdle { assertTrue(actions.single { it.label == label }.action()) }
    pass(600)
  }

  // Time

  @Test
  fun `it moves on by itself every five seconds, to the end`() {
    show()
    assertEquals(0 to 0, place)
    pass(3_800)
    assertEquals(0 to 0, place)
    pass(700)
    assertEquals(0 to 1, place)
    pass(5_100)
    assertEquals(0 to 2, place)
    pass(5_100)
    assertEquals(1 to 0, place)
    pass(11_000)
    assertEquals("the end", 2 to 0, place)
    compose.onNodeWithTag("memory-epilogue").assertIsDisplayed()
    pass(20_000)
    assertEquals("it stays", 2 to 0, place)
  }

  @Test
  fun `time that stood still has not passed`() {
    show()
    pass(3_000)
    compose.onNodeWithTag("memory-pause").performClick()
    pass(20_000)
    assertEquals(0 to 0, place)
    compose.onNodeWithTag("memory-pause").assertContentDescriptionEquals("Play memories")
    compose.onNodeWithTag("memory-pause").performClick()
    pass(500)
    assertEquals(0 to 0, place)
    pass(1_500)
    assertEquals(0 to 1, place)
  }

  @Test
  fun `holding shows the photo alone and stops the time, and is no tap`() {
    show()
    pass(3_000)
    player.performTouchInput { down(center) }
    pass(10_000)
    assertEquals(0 to 0, place)
    player.performTouchInput { up() }
    pass(300)
    assertEquals("not a tap", 0 to 0, place)
    pass(2_000)
    assertEquals(0 to 1, place)
  }

  @Test
  fun `nothing moves while it is not in front, or something lies over it`() {
    show()
    covered = true
    pass(9_000)
    assertEquals(0 to 0, place)
    covered = false
    pass(1_000)
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    pass(9_000)
    assertEquals(0 to 0, place)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    pass(5_200)
    assertEquals(0 to 1, place)
  }

  @Test
  fun `the screen stays awake while it plays, and not longer`() {
    show()
    assertTrue(view.keepScreenOn)
    compose.onNodeWithTag("memory-pause").performClick()
    pass(50)
    assertFalse(view.keepScreenOn)
    compose.onNodeWithTag("memory-pause").performClick()
    pass(50)
    assertTrue(view.keepScreenOn)
    compose.runOnIdle { play!!.at = 2 }
    pass(50)
    assertFalse("at the end", view.keepScreenOn)
    compose.onNodeWithTag("memory-close").performClick()
    pass(2_000)
    assertNull(play)
    assertFalse(view.keepScreenOn)
  }

  @Test
  fun `it waits a while for a photo that is not there yet, and goes on without one that does not come`() {
    val late = CompletableDeferred<Unit>()
    setUp = {
      pictures.inMemory = false
      pictures.waits = late
    }
    show()
    pass(4_600)
    assertEquals("not onto nothing", 0 to 0, place)
    late.complete(Unit)
    pass(200)
    assertEquals(0 to 1, place)
  }

  @Test
  fun `one that cannot be had holds nothing up`() {
    setUp = {
      pictures.inMemory = false
      pictures.missing = setOf(id("b"))
    }
    show()
    pass(4_700)
    assertEquals(0 to 1, place)
  }

  @Test
  fun `two ahead and the one before are loaded, and the others let go of`() {
    show(listOf(memory("long", *(0 until 9).map { alone("p$it") }.toTypedArray())))
    repeat(4) { tap(); pass(400) }
    val reel = play!!.now!!
    assertEquals(4, reel.at)
    assertEquals(listOf(3, 4, 5, 6), reel.shots.filter { it.sharp != null }.map { it.k })
  }

  // Photos that share a page

  /** The first is alone, the other three were taken at once and lie in a pile. */
  private val pile = memory("pile", photo("a"), photo("b"), photo("c"), photo("d"))
  private val reel get() = play!!.now!!

  @Test
  fun `photos of a page come one after another, each quick but the last`() {
    show(listOf(pile, two))
    pass(4_500)
    assertEquals(0 to 1, place)
    assertTrue(reel.shot.sheet.isShared)
    pass(2_500)
    assertEquals(0 to 2, place)
    pass(2_500)
    assertEquals(0 to 3, place)
    pass(2_500)
    assertEquals("the last has all its time", 0 to 3, place)
    pass(2_600)
    assertEquals(1 to 0, place)
  }

  @Test
  fun `one comes to the others on its page, and a step back takes it away again`() {
    show(listOf(pile))
    tap()
    pass(600)
    assertEquals("a page begins with its first", 1f, reel.seen, 0f)
    tap()
    assertTrue("on its way: ${reel.seen}", reel.seen > 1f && reel.seen < 2f)
    pass(1_500)
    assertEquals(2f, reel.seen, 0f)
    tap(.1f)
    assertEquals(0 to 1, place)
    pass(1_500)
    assertEquals(1f, reel.seen, 0f)
  }

  @Test
  fun `back from the next page the whole page is there`() {
    show(listOf(pile, two))
    repeat(4) { tap(); pass(700) }
    assertEquals(1 to 0, place)
    tap(.1f)
    pass(900)
    assertEquals(0 to 3, place)
    assertEquals(3f, reel.seen, 0f)
    assertEquals(listOf(1, 2, 3), reel.shots.drop(1).filter { it.sharp != null }.map { it.k })
  }

  @Test
  fun `with reduced motion one fades in at its place`() {
    show(listOf(pile), policy = MotionPolicy.Reduced)
    repeat(2) { tap(); pass(400) }
    assertEquals(0 to 2, place)
    assertEquals(2f, reel.seen, 0f)
  }

  @Test
  fun `the pictures of the whole page are held`() {
    show(listOf(memory("long", *(0 until 9).map { photo("p$it") }.toTypedArray())))
    repeat(3) { tap(); pass(400) }
    assertEquals(3, reel.at)
    assertEquals(listOf(1, 2, 3, 4, 5), reel.shots.filter { it.sharp != null }.map { it.k })
  }

  @Test
  fun `the moving part of a photo does not lie over the others on its page`() {
    show(listOf(memory("m", photo("a"), photo("b", motion = true), photo("c"))))
    tap()
    pass(600)
    assertTrue(reel.shot.sheet.isShared)
    assertEquals(0, world.clips.opened.size)
  }

  // Music

  private val loops = listOf("daylight", "finish").map { RecapTrack(it, 100, 755_968) }
  private val trip = memory("trip", alone("a"), alone("b"), facts = MemoryFacts(MemoryKind.Rule, rule = "recent_trip"))
  private val birthday = memory("birthday", alone("c"), facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice"))
  private val music get() = world.recaps.memorySound

  @Test
  fun `each memory has the loop that suits it, until another is chosen`() {
    setUp = { recaps.memorySound.run { tracks = loops; isPicked = true } }
    show(listOf(trip, birthday))
    assertEquals(listOf("daylight"), music.suggested)
    assertEquals("daylight", music.chosen?.id)
    assertFalse(music.isSilent)
    custom("Next memory")
    assertEquals("finish", music.chosen?.id)
    compose.onNodeWithTag("memory-music").performClick()
    pass(1_000)
    compose.onNodeWithTag("recap-music:picked").assertTextContains("Big Finish")
    compose.onNodeWithTag("recap-music:none").performClick()
    pass(100)
    assertNull(music.chosen)
    compose.onNodeWithTag("recap-music:picked").performClick()
    pass(100)
    assertEquals("finish", music.chosen?.id)
  }

  @Test
  fun `the photos wait while one chooses, and the music is heard`() {
    setUp = { recaps.memorySound.tracks = loops }
    show()
    compose.onNodeWithTag("memory-pause").performClick()
    pass(100)
    assertTrue("it stands still with the photos", music.isSilent)
    compose.onNodeWithTag("memory-pause").performClick()
    compose.onNodeWithTag("memory-music").performClick()
    pass(9_000)
    assertEquals(0 to 0, place)
    assertFalse(music.isSilent)
  }

  @Test
  fun `under music a film is silent, and the music waits for one that is heard`() {
    setUp = { recaps.memorySound.run { tracks = loops; isPicked = true } }
    show(listOf(memory("film", photo("v", film = true), photo("w"), facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice"))))
    assertEquals(true, clip.isMuted)
    assertFalse(music.isSilent)
    compose.onNodeWithTag("memory-sound").assertContentDescriptionEquals("Unmute").performClick()
    pass(50)
    assertEquals(false, clip.isMuted)
    assertTrue(music.isSilent)
    compose.runOnIdle { clip.listener!!.onEnd() }
    pass(700)
    assertEquals(0 to 1, place)
    assertFalse(music.isSilent)
  }

  @Test
  fun `a photo ends on the beat, and the music goes with the memories`() {
    setUp = { recaps.memorySound.run { tracks = loops; stays = 2_000f } }
    show()
    pass(1_500)
    assertEquals(0 to 1, place)
    compose.onNodeWithTag("memory-close").performClick()
    pass(2_000)
    assertEquals(1, music.closings)
  }

  @Test
  fun `a phone without music has no button for it`() {
    show()
    compose.onAllNodesWithTag("memory-music").assertCountIs(0)
  }

  // Taps

  @Test
  fun `a tap goes on, one at the side goes back, each with one tick`() {
    show()
    tap()
    assertEquals(0 to 1, place)
    assertEquals(Haptic.Tick.constant(), shadowOf(view).lastHapticFeedbackPerformed())
    tap(.5f)
    assertEquals("the middle goes on too", 0 to 2, place)
    tap(.1f)
    assertEquals(0 to 1, place)
    tap(.1f)
    tap(.1f)
    assertEquals("there is nothing before the first", 0 to 0, place)
    repeat(3) { tap() }
    assertEquals(1 to 0, place)
    pass(600)
    tap(.1f)
    assertEquals("the last of the one before", 0 to 2, place)
  }

  @Test
  fun `right to left the sides change places`() {
    show(language = "ar")
    tap(.2f)
    assertEquals(0 to 1, place)
    tap(.9f)
    assertEquals(0 to 0, place)
  }

  @Test
  fun `however fast the taps, each counts and there is a picture`() {
    show()
    repeat(3) {
      player.performTouchInput {
        down(Offset(width * .8f, height * .5f))
        up()
      }
      compose.mainClock.advanceTimeByFrame()
    }
    assertEquals(1 to 0, place)
    assertNotNull(play!!.now!!.shot.best)
  }

  // Swipes

  @Test
  fun `sideways is another memory, from its first photo`() {
    show()
    tap()
    drag(Offset(.9f, .5f), Offset(.2f, .5f))
    pass(700)
    assertEquals(1 to 0, place)
    drag(Offset(.1f, .5f), Offset(.8f, .5f))
    pass(700)
    assertEquals("also back", 0 to 0, place)
    drag(Offset(.1f, .5f), Offset(.8f, .5f))
    pass(700)
    assertEquals("nothing is before it", 0 to 0, place)
    drag(Offset(.6f, .5f), Offset(.5f, .5f), 900)
    pass(700)
    assertEquals("a little is nothing", 0 to 0, place)
    repeat(2) { drag(Offset(.9f, .5f), Offset(.2f, .5f)); pass(700) }
    assertEquals(2 to 0, place)
    compose.onNodeWithTag("memory-epilogue").assertIsDisplayed()
  }

  @Test
  fun `up is the next memory, and the end goes away with it`() {
    show()
    repeat(2) { drag(Offset(.5f, .8f), Offset(.5f, .3f)); pass(700) }
    assertEquals(2 to 0, place)
    drag(Offset(.5f, .8f), Offset(.5f, .5f))
    pass(2_500)
    assertNull(play)
  }

  @Test
  fun `a memory that slides can be caught and goes where it is let go`() {
    show()
    drag(Offset(.9f, .5f), Offset(.2f, .5f), 120)
    compose.mainClock.advanceTimeBy(48)
    player.performTouchInput { down(center) }
    pass(100)
    player.performTouchInput { moveBy(Offset(width * .6f, 0f)) }
    pass(50)
    player.performTouchInput { up() }
    pass(900)
    assertEquals(0, play!!.at)
  }

  @Test
  fun `down goes back into the card, or springs back when it was little`() {
    show()
    drag(Offset(.5f, .4f), Offset(.52f, .45f), 700)
    pass(700)
    assertNotNull(play)
    assertEquals(one.id, cards.hidden)
    drag(Offset(.5f, .3f), Offset(.5f, .7f))
    pass(30)
    assertNotNull("it is on its way", play)
    pass(2_000)
    assertNull(play)
    assertNull("its card is there again", cards.hidden)
    assertEquals(false, covers.last())
  }

  @Test
  fun `one that goes home is caught again`() {
    show()
    drag(Offset(.5f, .3f), Offset(.5f, .7f), 200)
    compose.mainClock.advanceTimeBy(48)
    player.performTouchInput { down(center) }
    pass(1_500)
    assertNotNull("it is held", play)
    player.performTouchInput { up() }
    pass(1_500)
    assertTrue(play == null || covers.last())
  }

  @Test
  fun `a finger the system takes away changes nothing`() {
    show()
    player.performTouchInput {
      down(center)
      moveBy(Offset(0f, 200f))
      cancel()
    }
    pass(900)
    assertEquals(0 to 0, place)
    assertEquals("it covers everything again", true, covers.last())
  }

  // Opening and closing

  @Test
  fun `its card leaves its place empty, and where it moved on another one does`() {
    show()
    assertEquals(one.id, cards.hidden)
    assertEquals(true, covers.last())
    drag(Offset(.9f, .5f), Offset(.2f, .5f))
    pass(800)
    assertEquals(two.id, cards.hidden)
    assertEquals("the lane follows beneath", two.id, cards.revealed.last())
  }

  @Test
  fun `it does not cover what is beneath while it flies`() {
    show(settle = false)
    compose.mainClock.advanceTimeBy(64)
    assertFalse(covers.lastOrNull() ?: false)
    pass(900)
    assertEquals(true, covers.last())
    compose.onNodeWithTag("memory-close").performClick()
    pass(32)
    assertEquals(false, covers.last())
    pass(2_000)
    assertNull(play)
  }

  @Test
  fun `without a card it opens and closes all the same`() {
    show(from = null)
    assertEquals(true, covers.last())
    compose.onNodeWithTag("memory-close").performClick()
    pass(2_000)
    assertNull(play)
  }

  @Test
  fun `closed, it lets go of its large pictures, once`() {
    show()
    assertEquals(0, world.pictures.closings)
    compose.onNodeWithTag("memory-close").performClick()
    pass(2_000)
    assertNull(play)
    assertEquals(1, world.pictures.closings)
  }

  @Test
  fun `with reduced motion it fades, and the time goes on as it did`() {
    show(policy = MotionPolicy.Reduced)
    assertEquals(true, covers.last())
    pass(4_400)
    assertEquals(0 to 1, place)
    drag(Offset(.9f, .5f), Offset(.2f, .5f))
    pass(400)
    assertEquals(1 to 0, place)
    compose.onNodeWithTag("memory-close").performClick()
    pass(100)
    assertNotNull("not at once", play)
    pass(400)
    assertNull(play)
  }

  private fun back(vararg progress: Float, commit: Boolean): Job = scope.launch {
    order.go(flow {
      for (p in progress) emit(BackGesture(p))
      if (!commit) throw CancellationException("let go")
    })
  }

  @Test
  fun `back leaves it, and a gesture that is let go does not`() {
    show()
    compose.runOnIdle { back(.2f, .6f, commit = false) }
    pass(1_200)
    assertNotNull(play)
    assertEquals(true, covers.last())
    compose.runOnIdle { back(.3f, .8f, commit = true) }
    pass(30)
    compose.runOnIdle { back(1f, commit = true) }
    assertTrue("a second one while it leaves is not the app's", order.isWaited)
    pass(2_000)
    assertNull(play)
    assertFalse(order.isWaited)
  }

  @Test
  fun `a second one is not opened over it`() {
    show()
    compose.runOnIdle { assertFalse(world.stage.open(listOf(two), 0, null)) }
    assertEquals(one.id, play!!.card.id)
  }

  @Test
  fun `starting over leads back to the first photo of the first`() {
    show()
    tap()
    compose.runOnIdle { play!!.at = 2 }
    pass(600)
    compose.onNodeWithTag("memory-again").performClick()
    pass(900)
    assertEquals(0 to 0, place)
    pass(4_800)
    assertEquals("and it goes on", 0 to 1, place)
  }

  // Films

  private val film = memory("film", photo("v", film = true), photo("w"))
  private val clip get() = world.clips.opened.last()

  @Test
  fun `a film plays to its end, and its bar is the film's`() {
    show(listOf(film))
    assertTrue(clip.isPlaying)
    assertEquals(false, clip.isMuted)
    pass(3_000)
    assertEquals("while its length is not known, none of it has passed", 0f, play!!.now!!.shot.t, 0f)
    compose.runOnIdle {
      clip.listener!!.onFrame()
      clip.progress = .4f
    }
    pass(12_000)
    assertEquals("its time is not five seconds", 0 to 0, place)
    assertEquals(.4f, play!!.now!!.shot.t, .01f)
    val first = clip
    compose.runOnIdle { first.listener!!.onEnd() }
    pass(100)
    assertEquals(0 to 1, place)
    pass(600)
    assertTrue(first.isReleased)
  }

  @Test
  fun `it stands still with everything else, and is silent when it was told to be`() {
    show(listOf(film))
    compose.onNodeWithTag("memory-pause").performClick()
    pass(50)
    assertFalse(clip.isPlaying)
    compose.onNodeWithTag("memory-pause").performClick()
    pass(50)
    assertTrue(clip.isPlaying)
    compose.onNodeWithTag("memory-sound").assertContentDescriptionEquals("Mute").performClick()
    pass(50)
    assertEquals(true, clip.isMuted)
    compose.onNodeWithTag("memory-sound").assertContentDescriptionEquals("Unmute")
    player.performTouchInput { down(center) }
    pass(400)
    assertFalse("held", clip.isPlaying)
    player.performTouchInput { up() }
    pass(400)
    assertTrue(clip.isPlaying)
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    pass(50)
    assertFalse("hidden", clip.isPlaying)
  }

  @Test
  fun `another app's sound, or pulled headphones, pause it`() {
    show(listOf(film))
    compose.runOnIdle { clip.listener!!.onInterrupted() }
    pass(50)
    assertFalse(clip.isPlaying)
    compose.onNodeWithTag("memory-pause").assertContentDescriptionEquals("Play memories")
  }

  @Test
  fun `one that fails, or is not here, is a picture like the others and says so`() {
    show(listOf(film))
    compose.runOnIdle { clip.listener!!.onFailed() }
    pass(100)
    compose.onNode(hasText("The video is not on your device and needs the server", substring = true)).assertExists()
    compose.onAllNodesWithTag("memory-sound").assertCountIs(0)
    pass(5_200)
    assertEquals(0 to 1, place)
  }

  @Test
  fun `offline there is no film, and time passes all the same`() {
    setUp = { clips.isThere = false }
    show(listOf(film))
    compose.onNode(hasText("needs the server", substring = true)).assertExists()
    pass(5_200)
    assertEquals(0 to 1, place)
  }

  @Test
  fun `a motion photo plays once, silently, and its photo has its time`() {
    show(listOf(memory("m", photo("x", motion = true), photo("y"))))
    assertEquals(true, clip.isMuted)
    assertTrue(clip.isPlaying)
    pass(6_000)
    assertEquals("not on while it plays", 0 to 0, place)
    compose.runOnIdle { clip.listener!!.onEnd() }
    pass(200)
    assertEquals(0 to 1, place)
  }

  // Actions

  @Test
  fun `a favorite shows once the server has accepted it`() {
    val answer = CompletableDeferred<Unit>()
    setUp = { actions.waits = answer }
    show()
    compose.onNodeWithTag("memory-pause").performClick()
    compose.onNodeWithTag("memory-favorite").assertContentDescriptionEquals("Favorite").performClick()
    pass(200)
    compose.onNodeWithTag("memory-favorite").assertContentDescriptionEquals("Favorite").performClick()
    answer.complete(Unit)
    pass(300)
    compose.onNodeWithTag("memory-favorite").assertContentDescriptionEquals("Unfavorite")
    assertEquals("asked once", listOf("favorite a.jpg true"), world.actions.done.toList())
    assertEquals(Haptic.ToggleOn.constant(), shadowOf(view).lastHapticFeedbackPerformed())
    compose.onNodeWithTag("memory-favorite").performClick()
    pass(300)
    compose.onNodeWithTag("memory-favorite").assertContentDescriptionEquals("Favorite")
    assertEquals("favorite a.jpg false", world.actions.done.last())
  }

  @Test
  fun `one the server refuses stays as it was, and is said`() {
    setUp = { actions.answer = AppError.Forbidden }
    show()
    compose.onNodeWithTag("memory-favorite").performClick()
    pass(300)
    compose.onNodeWithTag("memory-favorite").assertContentDescriptionEquals("Favorite")
    compose.onNodeWithTag("toast").assertIsDisplayed()
    assertEquals(Haptic.Reject.constant(), shadowOf(view).lastHapticFeedbackPerformed())
    pass(5_000)
    compose.onAllNodesWithTag("toast").assertCountIs(0)
  }

  @Test
  fun `sharing pauses, and says when it cannot be done`() {
    show()
    compose.onNodeWithTag("memory-share").performClick()
    pass(6_000)
    assertEquals(listOf("share a.jpg"), world.actions.done.toList())
    assertEquals(0 to 0, place)
    world.actions.shares = false
    compose.onNodeWithTag("memory-share").performClick()
    pass(300)
    compose.onNodeWithTag("toast").assertIsDisplayed()
  }

  @Test
  fun `what needs the server says so and does nothing, and what nobody may do is not there`() {
    setUp = { actions.offers = mapOf(MemoryAction.Favorite to Offer.Offline, MemoryAction.Timeline to Offer.Enabled) }
    show()
    compose.onNodeWithTag("memory-favorite").assertIsNotEnabled()
    assertEquals("Offline", compose.onNodeWithTag("memory-favorite").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    compose.onAllNodesWithTag("memory-share").assertCountIs(0)
    tap(.5f, .3f)
    assertEquals(emptyList<String>(), world.actions.done.toList())
  }

  @Test
  fun `the photo flies to its tile, or the player goes away over where it is shown`() {
    setUp = {
      actions.visit = object : TimelineVisit {
        override suspend fun tile() = RectF(10f, 300f, 110f, 400f)
        override fun hide(hidden: Boolean) {
          hiddenNow += hidden
        }
      }
    }
    show()
    compose.onNodeWithTag("memory-timeline").performClick()
    pass(50)
    assertEquals(listOf(true), hiddenNow)
    player.performTouchInput { down(center); up() }
    pass(2_000)
    assertNull("it cannot be taken from its way", play)
    assertEquals(listOf(true, false), hiddenNow)
    assertNull(cards.hidden)
  }

  private val hiddenNow = ArrayList<Boolean>()

  @Test
  fun `one that is shown nowhere stays open and is said`() {
    setUp = { actions.visit = null }
    show()
    compose.onNodeWithTag("memory-timeline").performClick()
    pass(400)
    assertNotNull(play)
    compose.onNodeWithText("This photo is not on your timeline").assertIsDisplayed()
    pass(200)
    world.actions.visit = TimelineVisit.Elsewhere
    compose.onNodeWithTag("memory-timeline").performClick()
    pass(2_000)
    assertNull(play)
  }

  // For everybody

  @Test
  fun `it says what is seen, and everything can be done without a gesture`() {
    show()
    player.assertContentDescriptionEquals("3 years ago, Photo 1 of 3, June 1, 2021, Lisbon")
    custom("Next photo")
    player.assertContentDescriptionEquals("3 years ago, Photo 2 of 3, June 1, 2021")
    custom("Previous photo")
    assertEquals(0 to 0, place)
    custom("Next memory")
    assertEquals(1 to 0, place)
    custom("Previous memory")
    assertEquals(0 to 0, place)
    custom("Pause memories")
    pass(9_000)
    assertEquals(0 to 0, place)
    custom("Play memories")
    custom("Close")
    pass(2_000)
    assertNull(play)
  }

  @Test
  fun `nothing of a page beside is told`() {
    show()
    compose.onAllNodesWithTag("memory-close").assertCountIs(1)
  }

  @Test
  fun `keys do what fingers do`() {
    show()
    player.performKeyInput { pressKey(Key.DirectionRight) }
    pass(50)
    assertEquals(0 to 1, place)
    player.performKeyInput { pressKey(Key.DirectionLeft) }
    pass(50)
    assertEquals(0 to 0, place)
    player.performKeyInput { pressKey(Key.PageDown) }
    pass(700)
    assertEquals(1 to 0, place)
    player.performKeyInput { pressKey(Key.Escape) }
    pass(2_000)
    assertNull(play)
  }

  @Test
  fun `a birthday has the age on each photo, and offline is told once`() {
    setUp = { online.value = false }
    show(listOf(memory("b", photo("x", LocalDate.of(2010, 5, 5)), photo("y", LocalDate.of(2020, 5, 5)), facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice"))))
    compose.onNodeWithText("Alice's birthday · 20 years old").assertIsDisplayed()
    tap()
    compose.onNodeWithText("Alice's birthday · 30 years old").assertIsDisplayed()
    compose.onNodeWithTag("memory-offline").assertIsDisplayed()
  }

  private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountIs(n: Int) = assertEquals(n, fetchSemanticsNodes().size)
}
