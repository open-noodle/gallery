package de.opennoodle.gallery.feature.viewer

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.CastPhase
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.api.CastShown
import de.opennoodle.gallery.core.api.CastState
import de.opennoodle.gallery.core.api.Casting
import de.opennoodle.gallery.core.api.SlideshowOrder
import de.opennoodle.gallery.core.api.SlideshowSettings
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `slideshow_page_test.dart`, with the clock in the test's hands; and what Flutter's slideshow does not have tests for. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class SlideshowScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene
  private lateinit var view: View
  private val covers = ArrayList<Boolean>()
  private val casting = FakeCasting()
  private val slide = 5_000L

  private fun show(
    vararg photos: AssetDetails,
    from: Long? = photos.first().ref.row.low,
    settings: SlideshowSettings = SlideshowSettings(look = de.opennoodle.gallery.core.api.SlideshowLook.Contain),
    policy: MotionPolicy = MotionPolicy.Full,
    restore: OpenShow? = null,
    clips: ClipSources = ClipSources.None,
  ) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        view = LocalView.current
        val made = remember {
          Scene(scope, casting, clips).also {
            scene = it
            it.settings.value = ViewerSettings(slideshow = settings)
          }
        }
        CompositionLocalProvider(LocalMotionPolicy provides policy) { SlideshowOverlay(made.stage, { covers += it }) }
      }
    }
    compose.mainClock.advanceTimeByFrame()
    compose.runOnIdle {
      scene.timelines.show(*photos)
      if (restore != null) scene.stage.restoreShow(restore) else scene.stage.play(TimelineScope.Album(id("album")), from?.let(::row))
    }
    pass(32)
  }

  private fun pass(ms: Long) {
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  /** The row of the slide that is shown. */
  private fun shown(): RowKey? = scene.stage.show?.row

  private fun progress(): Float = compose.onNodeWithTag("slideshow-progress", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

  private fun tap() {
    compose.onNodeWithTag("slide-current", useUnmergedTree = true).performTouchInput { click(center) }
    pass(32)
  }

  private fun custom(label: String) {
    val actions = compose.onNodeWithTag("slideshow").fetchSemanticsNode().config[SemanticsActions.CustomActions]
    compose.runOnIdle { assertTrue(actions.single { it.label == label }.action()) }
    pass(32)
  }

  @Test
  fun `it begins with the photo it was started from, and only that one is current`() {
    show(photo(1), photo(2), photo(3), from = 2)
    assertEquals(row(2), shown())
    compose.onNodeWithTag("slide-current", useUnmergedTree = true).assertIsDisplayed()
    compose.onNodeWithTag("slideshow-leaving").assertDoesNotExist()
    assertTrue("it covers what is beneath", covers.last())
  }

  @Test
  fun `the next photo comes once the time has passed`() {
    show(photo(1), photo(2), photo(3))
    pass(slide - 200)
    assertEquals(row(1), shown())
    pass(400)
    assertEquals(row(2), shown())
  }

  @Test
  fun `the photo that leaves fades out over the one that comes`() {
    show(photo(1), photo(2))
    pass(slide + 50)
    compose.onNodeWithTag("slideshow-leaving").assertExists()
    pass(1_200)
    compose.onNodeWithTag("slideshow-leaving").assertDoesNotExist()
  }

  @Test
  fun `the bar shows how much of the photo's time has passed`() {
    show(photo(1), photo(2))
    tap()
    pass(slide * 45 / 100)
    assertEquals(.45f, progress(), .04f)
  }

  @Test
  fun `a tap shows the controls, and another hides them`() {
    show(photo(1), photo(2))
    compose.onNodeWithTag("slideshow-controls").assertDoesNotExist()
    tap()
    compose.onNodeWithTag("slideshow-controls").assertIsDisplayed()
    tap()
    pass(400)
    compose.onNodeWithTag("slideshow-controls").assertDoesNotExist()
  }

  @Test
  fun `while it plays the controls hide by themselves`() {
    show(photo(1), photo(2), photo(3))
    tap()
    pass(1_000)
    compose.onNodeWithTag("slideshow-controls").assertIsDisplayed()
    pass(2_600)
    compose.onNodeWithTag("slideshow-controls").assertDoesNotExist()
  }

  @Test
  fun `paused, nothing moves, and it resumes where it was`() {
    show(photo(1), photo(2))
    pass(slide * 64 / 100)
    tap()
    compose.onNodeWithTag("slideshow-play").performClick()
    pass(32)
    val held = progress()
    pass(slide * 2)
    assertEquals(held, progress(), .001f)
    assertEquals(row(1), shown())
    assertTrue(scene.stage.show!!.paused)
    compose.onNodeWithTag("slideshow-play").performClick()
    pass(slide * 30 / 100)
    assertEquals(row(1), shown())
    pass(slide * 10 / 100)
    assertEquals(row(2), shown())
  }

  @Test
  fun `a photo swiped to gets its whole time`() {
    show(photo(1), photo(2), photo(3))
    pass(slide * 75 / 100)
    compose.onNodeWithTag("slideshow-pages").performTouchInput { swipeLeft() }
    pass(600)
    assertEquals(row(2), shown())
    pass(slide - 900)
    assertEquals(row(2), shown())
    pass(600)
    assertEquals(row(3), shown())
  }

  @Test
  fun `without repeat it stops at the last, and says it can play again`() {
    show(photo(1), photo(2), settings = SlideshowSettings(repeat = false))
    pass(slide * 3)
    assertEquals(row(2), shown())
    assertTrue(scene.stage.show!!.paused)
    tap()
    compose.onNodeWithTag("slideshow-play").assertExists()
  }

  @Test
  fun `backward goes the other way and wraps`() {
    show(photo(1), photo(2), photo(3), from = 1, settings = SlideshowSettings(order = SlideshowOrder.Backward))
    pass(slide + 100)
    assertEquals(row(3), shown())
  }

  @Test
  fun `with videos left out a video is passed over`() {
    show(photo(1), photo(2, kind = AssetKind.Video), photo(3), settings = SlideshowSettings(playVideos = false))
    pass(slide + 100)
    assertEquals(row(3), shown())
  }

  @Test
  fun `a video plays to its end, and the slideshow moves on when it ends`() {
    val clips = FakeClips()
    show(photo(1, kind = AssetKind.Video), photo(2), clips = clips)
    val clip = clips.made.single()
    assertTrue(clip.playing)
    // It plays on beyond the photo's time while it moves.
    clip.position = 2_500
    pass(slide + 100)
    clip.position = 5_000
    pass(slide + 100)
    assertEquals(row(1), shown())
    compose.runOnIdle { clip.end() }
    pass(64)
    assertEquals(row(2), shown())
  }

  @Test
  fun `the clip pauses and plays with the slideshow`() {
    val clips = FakeClips()
    show(photo(1, kind = AssetKind.Video), photo(2), clips = clips)
    val clip = clips.made.single()
    custom("Pause")
    assertFalse(clip.playing)
    custom("Play")
    assertTrue(clip.playing)
  }

  @Test
  fun `a video another app interrupts pauses the slideshow, which then stays on it`() {
    val clips = FakeClips()
    show(photo(1, kind = AssetKind.Video), photo(2), clips = clips)
    val clip = clips.made.single()
    compose.runOnIdle { clip.interrupt() }
    pass(slide * 2)
    assertEquals(row(1), shown())
    assertTrue(scene.stage.show!!.paused)
    custom("Play")
    assertTrue(clip.playing)
  }

  @Test
  fun `the pictures of slides go with them`() {
    show(photo(1), photo(2), photo(3))
    pass(slide + 1_500)
    assertEquals(row(2), shown())
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    pass(32)
    assertNull(scene.stage.show)
    val kept = scene.pictures.made.filter { !it.isRecycled }
    assertTrue("${kept.size} of ${scene.pictures.made.size} pictures kept", kept.isEmpty())
  }

  @Test
  fun `TalkBack can pause, go on and leave without the controls`() {
    show(photo(1), photo(2), photo(3))
    custom("Pause")
    assertTrue(scene.stage.show!!.paused)
    custom("Next")
    assertEquals(row(2), shown())
    custom("Exit Slideshow")
    assertNull(scene.stage.show)
  }

  @Test
  fun `back leaves it, and the screen may sleep again`() {
    show(photo(1), photo(2))
    assertTrue("the screen stays on", view.keepScreenOn)
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    pass(32)
    assertNull(scene.stage.show)
    assertFalse(view.keepScreenOn)
    assertFalse(covers.last())
  }

  @Test
  fun `after process death it goes on at the photo it was at, paused if it was`() {
    show(photo(1), photo(2), photo(3), restore = OpenShow(TimelineScope.Album(id("album")), row(3), seed = 1, paused = true))
    assertEquals(row(3), shown())
    pass(slide * 2)
    assertEquals(row(3), shown())
    assertTrue(scene.stage.show!!.paused)
  }

  @Test
  fun `a list that empties ends it`() {
    show(photo(1), photo(2))
    compose.runOnIdle { scene.timelines.state.value = TimelineState.Ready(list()) }
    pass(64)
    assertNull(scene.stage.show)
  }

  @Test
  fun `one with nothing to show never starts`() {
    show(photo(1, kind = AssetKind.Video), settings = SlideshowSettings(playVideos = false))
    assertNull(scene.stage.show)
  }

  @Test
  fun `its own settings change the time at once`() {
    show(photo(1), photo(2), photo(3))
    tap()
    compose.onNodeWithTag("slideshow-settings-button").performClick()
    pass(400)
    compose.onNodeWithTag("slideshow-options").assertExists()
    assertTrue("it waits while its settings are open", scene.stage.show!!.paused)
    compose.onNodeWithTag("slideshow-order:Backward").performClick()
    pass(32)
    assertEquals(SlideshowOrder.Backward, scene.settings.value.slideshow.order)
    compose.onNodeWithTag("slideshow-repeat").performClick()
    pass(32)
    assertFalse(scene.settings.value.slideshow.repeat)
  }

  @Test
  fun `while casting, each photo is shown on the television too`() {
    casting.state.value = CastState(CastPhase.Connected, CastReceiver("tv", "Living room"))
    show(photo(1), photo(2))
    pass(64)
    assertEquals(listOf(row(1)), casting.shown.map { it.ref.row })
    pass(slide + 100)
    assertEquals(listOf(row(1), row(2)), casting.shown.map { it.ref.row })
  }

  @Test
  fun `with reduced motion the photo does not zoom, and still fades quickly`() {
    show(photo(1), photo(2), policy = MotionPolicy.Reduced)
    pass(slide + 50)
    compose.onNodeWithTag("slideshow-leaving").assertExists()
    pass(300)
    compose.onNodeWithTag("slideshow-leaving").assertDoesNotExist()
    assertEquals(1f, slideZoom(.5f, false, reduced = true))
  }
}

/** A television that shows whatever it is sent. */
class FakeCasting : Casting {
  override val isAvailable = true
  override val state = MutableStateFlow(CastState())
  val shown = ArrayList<AssetDetails>()
  override suspend fun discover() = listOf(CastReceiver("tv", "Living room"))
  override suspend fun connect(receiver: CastReceiver): AppError? {
    state.value = CastState(CastPhase.Connected, receiver)
    return null
  }

  override suspend fun show(photo: AssetDetails, again: Boolean): CastShown {
    if (photo.ref.remote == null) return CastShown.DeviceOnly
    shown += photo
    state.value = state.value.copy(showing = photo.ref.remote)
    return CastShown.Shown
  }

  override fun play(on: Boolean) = Unit
  override fun seek(toMs: Long) = Unit
  override fun stop() = Unit
  override suspend fun disconnect() {
    state.value = CastState()
  }
}

/** Clips that play when told, and end when the test says. */
class FakeClips : ClipSources {
  val made = ArrayList<FakeClip>()
  override fun open(photo: AssetDetails, original: Boolean): Clip = FakeClip().also { made += it }
}

class FakeClip : Clip {
  var listener: Clip.Listener? = null
  var playing = false

  /** "play" and "pause", as they were asked for. */
  val asked = ArrayList<String>()
  val sought = ArrayList<Long>()
  var into: android.view.TextureView? = null
  var starts = 0
  var detached = false
  var released = 0
  var muted = false
  private var ended = false

  override fun start(into: android.view.TextureView, listener: Clip.Listener) {
    this.listener = listener
    this.into = into
    starts++
    if (detached && ended) listener.onEnd()
    detached = false
  }

  override fun detach() {
    listener = null
    detached = true
  }

  override fun play(on: Boolean) {
    playing = on
    if (on) ended = false
    asked += if (on) "play" else "pause"
  }

  override val isPlaying get() = playing
  override fun loop(on: Boolean) = Unit
  override fun mute(on: Boolean) {
    muted = on
  }

  override var position = 0L
  override val duration = 10_000L
  override fun seek(to: Long) {
    sought += to
  }

  override fun release() {
    playing = false
    released++
  }

  fun end() {
    playing = false
    ended = true
    listener?.onEnd()
  }

  /** It could not be played, as a stream without its server. */
  fun fail() {
    playing = false
    listener?.onFailed()
  }

  /** Another app took the sound, and the player stopped. */
  fun interrupt() {
    playing = false
    listener?.onInterrupted()
  }
}
