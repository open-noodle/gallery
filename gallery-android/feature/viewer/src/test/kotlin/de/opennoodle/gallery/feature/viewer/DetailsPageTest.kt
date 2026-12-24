package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A picture and its details are one page that scrolls (`asset_page.widget.dart`). Where a video is shows where its picture is. */
@RunWith(AndroidJUnit4::class)
class DetailsPageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val clips = FakeClips()
  private lateinit var scene: Scene
  private val film = photo(1, kind = AssetKind.Video)
  private var policy = MotionPolicy.Full

  /** How high the keyboard is; null in a test without one, as the insets' override keeps the window's saved state from what is in it. */
  private var keyboard by mutableStateOf<Dp?>(null)

  /** How many lines the details of each photo have; more than any window holds, if nothing else is said. */
  private val lines = mutableStateMapOf<Long, Int>()

  /** Whose details were told that they may make what is costly. */
  private val rested = ArrayList<Long>()

  @Composable
  private fun Lines(photo: AssetDetails) = Column(Modifier.fillMaxWidth()) {
    val n = photo.ref.row.low
    if (LocalDetailsHaveRested.current) SideEffect { if (n !in rested) rested += n }
    Row(Modifier.horizontalScroll(rememberScrollState()).testTag("people-$n")) { repeat(20) { Text("$it", Modifier.width(80.dp).height(64.dp)) } }
    var text by remember { mutableStateOf("") }
    repeat(lines[n] ?: 40) {
      if (it == 12) BasicTextField(text, { new -> text = new }, Modifier.fillMaxWidth().height(40.dp).testTag("field-$n"))
      Text(if (it == 0 && photo.isFavorite) "a favorite" else "line $it", Modifier.height(40.dp).testTag("line-$n-$it").then(if (it == 15) Modifier.focusable() else Modifier))
    }
  }

  private fun content(size: DpSize): @Composable () -> Unit = {
    val scope = rememberCoroutineScope()
    Window(size) {
      CompositionLocalProvider(LocalMotionPolicy provides policy) {
        val made = remember { if (::scene.isInitialized) scene else Scene(scope, given = clips).also { scene = it } }
        Keyboard { ViewerOverlay(made.stage, { made.covers = it }) { Lines(it) } }
      }
    }
  }

  @Composable
  private fun Keyboard(content: @Composable () -> Unit) {
    val high = with(LocalDensity.current) { (keyboard ?: return content()).roundToPx() }
    val ime = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, high)).build()
    DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(ime), content)
  }

  private fun open(vararg photos: AssetDetails) {
    compose.runOnIdle {
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), photos.first().ref.row)
    }
    compose.waitForIdle()
    frame()
  }

  private fun show(vararg photos: AssetDetails = arrayOf(film), size: DpSize = Phone) {
    val shown = content(size)
    compose.setContent { shown() }
    open(*photos)
  }

  private fun frame() {
    compose.runOnIdle { clips.made.lastOrNull()?.listener?.onFrame() }
    compose.waitForIdle()
  }

  private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.toSize()) }

  private val window get() = bounds("viewer")
  private val dp get() = with(compose.onNodeWithTag("viewer").fetchSemanticsNode().layoutInfo.density) { 1.dp.toPx() }
  private val picture get() = bounds("viewer-clip")

  /** Where the details begin on the screen: those of the picture in front, as its neighbours have theirs beside it. */
  private val details get() = compose.onAllNodesWithTag("viewer-details").fetchSemanticsNodes().map { it.positionInRoot }.single { it.x == window.left }.y

  private fun touch(block: TouchInjectionScope.() -> Unit) = compose.onNodeWithTag("viewer").performTouchInput(block)

  /** A finger goes [by] dp down (or up, below 0) from [from] of the window's height, and stands still before it is lifted. */
  private fun drag(by: Float, from: Float = .5f, lift: Boolean = true) {
    val unit = dp
    touch {
      down(Offset(centerX, height * from))
      // The touch slop first, which moves nothing.
      moveBy(Offset(0f, if (by < 0) -viewConfiguration.touchSlop else viewConfiguration.touchSlop))
      repeat(10) { moveBy(Offset(0f, by * unit / 10), 32) }
      if (lift) {
        advanceEventTime(500)
        move()
        up()
      }
    }
    compose.waitForIdle()
  }

  /** Quicker than a drag: about 2000 dp a second. */
  private fun flick(by: Float, from: Float = .5f) {
    val unit = dp
    touch {
      down(Offset(centerX, height * from))
      repeat(5) { moveBy(Offset(0f, by * unit / 5), 16) }
      up()
    }
    compose.waitForIdle()
  }

  private fun sideways(forward: Boolean, at: Float = .7f) {
    touch {
      down(Offset(if (forward) width * .8f else width * .2f, height * at))
      repeat(10) { moveBy(Offset((if (forward) -width else width) * .06f, 0f), 16) }
      up()
    }
    compose.waitForIdle()
    frame()
  }

  /** A swipe to the next page while the clock is held, which goes on after it. */
  private fun turnPage(at: Float? = null) {
    touch {
      down(Offset(width * .8f, at ?: (height * .7f)))
      repeat(10) { moveBy(Offset(-width * .06f, 0f), 16) }
      up()
    }
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
  }

  private fun back() {
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  private fun assertAtStop() {
    assertEquals("the details begin a third of the way down", window.height / 3, details, 1.5f)
    if (scene.stage.opened?.row == row(1)) assertEquals("right below the picture, over its lowest edge", picture.bottom - 24 * dp, details, 1.5f)
  }

  private fun assertClosed(whole: Rect) {
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    assertEquals(whole, picture)
    assertNotNull("the viewer is still open", scene.stage.opened)
  }

  // ---- up and down

  @Test
  fun `swiped up, the page goes with the finger, and the picture keeps its size`() {
    show()
    val whole = picture
    drag(-100f, lift = false)
    assertEquals(whole.top - 100 * dp, picture.top, 2f)
    assertEquals(whole.size, picture.size)
    assertEquals("the details come up with it", picture.bottom - 24 * dp, details, 1.5f)
    touch { up() }
    compose.waitForIdle()
    assertAtStop()
    assertEquals(whole.size, picture.size)
  }

  @Test
  fun `let go slowly, it goes back only if the picture is close`() {
    show()
    val whole = picture
    drag(-25f)
    assertClosed(whole)
    drag(-40f)
    assertAtStop()
    // From the stop it is the scroller that has the finger.
    drag(180f, from = .6f)
    assertAtStop()
    // 283 dp from there to the picture.
    drag(260f, from = .4f)
    assertClosed(whole)
  }

  @Test
  fun `let go fast, it goes where it was heading`() {
    show()
    val whole = picture
    flick(-160f)
    assertAtStop()
    flick(160f)
    assertClosed(whole)
  }

  @Test
  fun `beyond the stop it scrolls on, and the picture leaves at the top`() {
    show()
    flick(-160f)
    drag(-400f, from = .9f)
    assertEquals(window.height / 3 - 400 * dp, details, 3f)
    assertTrue("the picture is gone: ${picture.bottom}", picture.bottom < 0f)
    compose.onNodeWithTag("line-1-15").assertIsDisplayed()
  }

  @Test
  fun `flung back from below, it halts at the stop, and the next swipe goes to the picture`() {
    show()
    val whole = picture
    flick(-160f)
    drag(-300f, from = .9f)
    flick(300f, from = .3f)
    assertAtStop()
    flick(160f)
    assertClosed(whole)
  }

  @Test
  fun `a swipe that brings the picture back ends there, and closes no viewer`() {
    show()
    val whole = picture
    flick(-160f)
    drag(500f, from = .4f, lift = false)
    assertEquals("not pulled further down", whole, picture)
    assertTrue("nothing beneath shows", scene.covers)
    touch { up() }
    compose.waitForIdle()
    assertClosed(whole)
    // The same when the swipe began with the details closed.
    touch {
      down(center)
      repeat(5) { moveBy(Offset(0f, -30f)) }
      repeat(20) { moveBy(Offset(0f, 30f)) }
    }
    compose.waitForIdle()
    assertEquals(whole, picture)
    touch { up() }
    compose.waitForIdle()
    assertClosed(whole)
  }

  @Test
  fun `a pull down on the picture still closes the viewer`() {
    show()
    flick(300f, from = .3f)
    assertNull(scene.stage.opened)
  }

  @Test
  fun `back and a tap on the picture go back to it, wherever the page is`() {
    show()
    val whole = picture
    flick(-160f)
    back()
    assertClosed(whole)

    flick(-160f)
    drag(-300f, from = .9f)
    back()
    assertClosed(whole)

    // The outer quarter would go to another photo while the details are closed.
    compose.runOnIdle { scene.settings.value = ViewerSettings(tapToNavigate = true) }
    flick(-160f)
    touch { click(Offset(width * .95f, height * .2f)) }
    compose.waitForIdle()
    assertClosed(whole)
    back()
    assertNull("and the next back closes the viewer", scene.stage.opened)
  }

  @Test
  fun `a tap in the details closes nothing`() {
    show()
    flick(-160f)
    compose.onNodeWithTag("line-1-2").performTouchInput { click() }
    compose.waitForIdle()
    assertAtStop()
  }

  @Test
  fun `above its open details the picture is not zoomed`() {
    show()
    val whole = picture
    flick(-160f)
    touch {
      val spot = Offset(centerX, height * .2f)
      pinch(spot - Offset(10f, 0f), spot - Offset(60f, 0f), spot + Offset(10f, 0f), spot + Offset(60f, 0f))
    }
    compose.waitForIdle()
    assertEquals(whole.size, picture.size)
    assertAtStop()
  }

  @Test
  fun `what scrolls the page without a finger leaves it at its stops`() {
    show()
    val whole = picture
    flick(-160f)
    val page = compose.onNodeWithTag("viewer-details-page")
    page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100f) }
    compose.waitForIdle()
    assertAtStop()
    page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -900f) }
    compose.waitForIdle()
    assertClosed(whole)
  }

  @Test
  fun `scrolled again by a wheel while it goes to its stop, it gets there all the same`() {
    show()
    flick(-160f)
    val page = compose.onNodeWithTag("viewer-details-page")
    compose.mainClock.autoAdvance = false
    page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -60f) }
    compose.mainClock.advanceTimeBy(600)
    page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -40f) }
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    assertAtStop()
  }

  @Test
  fun `scrolled in one step, as by a key, it does not stay between its stops either`() {
    show()
    val whole = picture
    flick(-160f)
    // So far down that a page up ends between the stop and the picture.
    repeat(2) { drag(-400f, from = .9f) }
    compose.onNodeWithTag("line-1-15").requestFocus()
    fun pageUp() {
      compose.onNodeWithTag("line-1-15").performKeyInput { pressKey(Key.PageUp) }
      compose.waitForIdle()
    }
    pageUp()
    assertAtStop()
    pageUp()
    assertClosed(whole)
    compose.onNodeWithTag("viewer-details-back").assertDoesNotExist()
  }

  @Test
  fun `a touch that the system takes away opens nothing`() {
    show()
    val whole = picture
    drag(-90f, lift = false)
    assertTrue(picture.top < whole.top)
    touch { cancel() }
    compose.waitForIdle()
    assertClosed(whole)
    assertTrue("it plays on", clips.made.single().playing)
  }

  @Test
  fun `details with little in them still reach the stop`() {
    lines[1] = 1
    show()
    flick(-160f)
    assertAtStop()
    assertEquals("they fill the window", window.bottom, bounds("viewer-details").bottom, 1.5f)
  }

  @Test
  fun `over a picture as high as the window, the details fade in`() {
    show(size = DpSize(400.dp, 300.dp))
    fun alpha(): Float {
      val layer = compose.onNodeWithTag("viewer-details").fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier }
        .filterIsInstance<InspectableValue>().single { it.nameFallback == "graphicsLayer" }
      @Suppress("UNCHECKED_CAST")
      val block = layer.inspectableElements.single { it.name == "block" }.value as GraphicsLayerScope.() -> Unit
      return compose.runOnIdle { GraphicsLayerScope().apply(block).alpha }
    }
    drag(-12f, lift = false)
    assertEquals("half of the 24 dp they lie over it", .5f, alpha(), .1f)
    val more = 20 * dp
    touch { moveBy(Offset(0f, -more)) }
    compose.waitForIdle()
    assertEquals(1f, alpha())
  }

  /** A layer that is half there is drawn into a buffer of its own, and one as large as the window held up the swipe's first frame (#1532). */
  @Test
  fun `nothing large that fades with the page takes a buffer of its own`() {
    show()
    fun fading(tag: String): List<String> {
      val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
      return generateSequence(node.layoutInfo) { it.parentInfo }.flatMap { info ->
        info.getModifierInfo().map { it.modifier }.filterIsInstance<InspectableValue>().filter { it.nameFallback == "graphicsLayer" }.mapNotNull { layer ->
          @Suppress("UNCHECKED_CAST")
          val block = layer.inspectableElements.singleOrNull { it.name == "block" }?.value as? GraphicsLayerScope.() -> Unit ?: return@mapNotNull null
          val scope = compose.runOnIdle { GraphicsLayerScope().apply(block) }
          val isLarge = info.width > 100 * dp && info.height > 100 * dp
          "alpha ${scope.alpha} ${info.width}x${info.height}".takeIf { isLarge && scope.alpha > 0f && scope.alpha < 1f && scope.compositingStrategy != CompositingStrategy.ModulateAlpha }
        }
      }.toList()
    }
    drag(-12f, lift = false)
    assertEquals("the details", emptyList<String>(), fading("viewer-details"))
    val more = window.height / 4
    touch { moveBy(Offset(0f, -more)) }
    compose.waitForIdle()
    assertEquals("the strip under the status bar", emptyList<String>(), fading("viewer-details-strip"))
    assertEquals("the way back", emptyList<String>(), fading("viewer-details-back"))
  }

  @Test
  fun `the page is the same in a wide window`() {
    show(size = DpSize(915.dp, 412.dp))
    flick(-120f)
    assertAtStop()
    assertEquals("the whole width", window.width, bounds("viewer-details").width, 1f)
  }

  @Test
  fun `in a very low window the details still come up`() {
    // A third of the way down would be less than 60 dp up.
    show(size = DpSize(400.dp, 120.dp))
    val whole = picture
    drag(-45f)
    assertEquals("60 dp up", whole.top - 60 * dp, picture.top, 1.5f)
    back()
    assertClosed(whole)
  }

  // ---- sideways

  @Test
  fun `swiped sideways, the next one comes with its details at its stop`() {
    show(film, photo(2), photo(3))
    flick(-160f)
    drag(-200f, from = .9f)
    sideways(forward = true)
    assertEquals(row(2), scene.stage.opened?.row)
    compose.onNodeWithTag("line-2-0").assertIsDisplayed()
    assertEquals(window.height / 3, compose.onNodeWithTag("line-2-0").top() - head(), 2f)
  }

  /** What is above the first line in the details. */
  private fun head() = (10 + 4 + 16 + 64) * dp

  private fun androidx.compose.ui.test.SemanticsNodeInteraction.top() = fetchSemanticsNode().positionInRoot.y

  @Test
  fun `each is where it was left, until the details are closed`() {
    show(film, photo(2), photo(3), photo(4))
    flick(-160f)
    drag(-200f, from = .9f)
    val left = compose.onNodeWithTag("line-1-10").top()
    // So far away that its page is gone meanwhile.
    repeat(3) { sideways(forward = true) }
    assertEquals(row(4), scene.stage.opened?.row)
    repeat(3) { sideways(forward = false) }
    assertEquals(row(1), scene.stage.opened?.row)
    assertEquals(left, compose.onNodeWithTag("line-1-10").top(), 2f)

    sideways(forward = true)
    back()
    sideways(forward = false)
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    flick(-160f)
    assertAtStop()
  }

  @Test
  fun `the neighbours' details are made once the page rests, not while it moves`() {
    show(film, photo(2))
    drag(-100f, lift = false)
    compose.onAllNodesWithTag("viewer-details").assertCountEquals(1)
    compose.mainClock.autoAdvance = false
    touch { up() }
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    assertTrue("on its way", details > window.height / 3 + 10 * dp)
    compose.onAllNodesWithTag("viewer-details").assertCountEquals(1)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    compose.onAllNodesWithTag("viewer-details").assertCountEquals(2)
  }

  @Test
  fun `what is costly in the details waits until they are in front and at rest`() {
    show(film, photo(2))
    drag(-100f, lift = false)
    assertEquals("under the finger", emptyList<Long>(), rested)
    compose.mainClock.autoAdvance = false
    touch { up() }
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    assertTrue("on its way", details > window.height / 3 + 10 * dp)
    assertEquals(emptyList<Long>(), rested)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    assertEquals("its neighbour has its details, but is not in front", listOf(1L), rested)
    drag(-100f, from = .9f, lift = false)
    touch { up() }
    sideways(forward = true)
    assertEquals(listOf(1L, 2L), rested)
    // Opened again, they are made anew, and wait as before.
    back()
    rested.clear()
    drag(-100f, lift = false)
    assertEquals(emptyList<Long>(), rested)
  }

  @Test
  fun `where it was left, it is again once the details are as long as they were`() {
    show(film, photo(2), photo(3), photo(4))
    flick(-160f)
    drag(-300f, from = .9f)
    val left = compose.onNodeWithTag("line-1-10").top()
    repeat(3) { sideways(forward = true) }
    // What the server says of it has not come yet.
    compose.runOnIdle { lines[1] = 11 }
    repeat(3) { sideways(forward = false) }
    assertTrue("too short", compose.onNodeWithTag("line-1-10").top() > left + 20 * dp)
    compose.runOnIdle { lines[1] = 40 }
    compose.waitForIdle()
    assertEquals(left, compose.onNodeWithTag("line-1-10").top(), 2f)
  }

  @Test
  fun `read on after a sharper picture came, of another shape by a little, it is where it was left last`() {
    val shown = content(Phone)
    compose.setContent { shown() }
    val sharper = kotlinx.coroutines.CompletableDeferred<Unit>()
    compose.runOnIdle {
      scene.pictures.heldPreviews[row(1)] = sharper
      scene.pictures.previewHeights[row(1)] = 32
    }
    open(film, photo(2), photo(3), photo(4))
    flick(-160f)
    drag(-50f, from = .9f)
    val before = compose.onNodeWithTag("line-1-10").top()
    compose.runOnIdle { sharper.complete(Unit) }
    compose.waitForIdle()
    assertEquals("the details stay", before, compose.onNodeWithTag("line-1-10").top(), 1.5f)
    drag(-200f, from = .9f)
    val left = compose.onNodeWithTag("line-1-10").top()
    assertTrue(left < before - 150 * dp)
    repeat(3) { sideways(forward = true) }
    repeat(3) { sideways(forward = false) }
    assertEquals(left, compose.onNodeWithTag("line-1-10").top(), 2f)
  }

  @Test
  fun `closed on one, they are closed on its neighbours`() {
    show(film, photo(2))
    val whole = picture
    flick(-160f)
    sideways(forward = true)
    back()
    assertEquals(row(2), scene.stage.opened?.row)
    sideways(forward = false)
    assertClosed(whole)
  }

  @Test
  fun `a row in the details scrolls by itself, and at its end the next swipe turns the page`() {
    show(film, photo(2), photo(3))
    flick(-160f)
    val at = bounds("people-1").center.y
    fun range() = compose.onNodeWithTag("people-1").fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
    /** Slowly, so that the last one comes to the end of the row under the finger, and pulls on. */
    fun swipe() {
      touch {
        down(Offset(width * .9f, at))
        repeat(20) { moveBy(Offset(-width * .04f, 0f), 32) }
        advanceEventTime(500)
        move()
        up()
      }
      compose.waitForIdle()
    }
    var swipes = 0
    while (range().value() < range().maxValue()) {
      swipe()
      assertEquals("swipe ${++swipes}", row(1), scene.stage.opened?.row)
    }
    assertTrue("$swipes", swipes > 2)
    swipe()
    assertEquals(row(2), scene.stage.opened?.row)
  }

  @Test
  fun `flicked to its end, a row leaves the next swipe to the page`() {
    show(film, photo(2))
    flick(-160f)
    val at = bounds("people-1").center.y
    fun range() = compose.onNodeWithTag("people-1").fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
    compose.onNodeWithTag("people-1").performSemanticsAction(SemanticsActions.ScrollBy) { it(range().maxValue() - 30 * dp, 0f) }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    touch {
      down(Offset(width * .8f, at))
      repeat(5) { moveBy(Offset(-width * .05f, 0f), 8) }
      up()
    }
    compose.mainClock.advanceTimeBy(400)
    assertEquals(range().maxValue(), range().value(), .5f)
    turnPage(at)
    assertEquals(row(2), scene.stage.opened?.row)
  }

  @Test
  fun `pulled again right after it was flicked back, the page stays with the finger`() {
    show()
    val whole = picture
    val unit = dp
    compose.mainClock.autoAdvance = false
    drag(-60f, lift = false)
    touch {
      repeat(3) { moveBy(Offset(0f, 15 * unit), 8) }
      up()
    }
    compose.mainClock.advanceTimeBy(100)
    drag(-90f, lift = false)
    compose.mainClock.advanceTimeBy(1_000)
    assertEquals(whole.top - 90 * dp, picture.top, 3f)
    compose.mainClock.autoAdvance = true
  }

  @Test
  fun `once the picture is back after a small pull, nothing lies over it`() {
    show()
    val whole = picture
    compose.mainClock.autoAdvance = false
    drag(-25f)
    // The spring goes on for longer than that, unseen.
    compose.mainClock.advanceTimeBy(300)
    assertEquals(whole, picture)
    compose.onNodeWithTag("viewer-details-page").assertDoesNotExist()
    compose.mainClock.autoAdvance = true
  }

  @Test
  fun `a page that looks still lets the next swipe turn it`() {
    show(film, photo(2))
    compose.mainClock.autoAdvance = false
    flick(-160f)
    compose.mainClock.advanceTimeBy(500)
    assertAtStop()
    turnPage()
    assertEquals(row(2), scene.stage.opened?.row)
  }

  /** The film is open when its list changes: [before] it and [after] it. */
  private fun assertStaysWhile(before: List<AssetDetails>, after: List<AssetDetails>) {
    show(film, photo(2))
    flick(-160f)
    drag(-300f, from = .9f)
    val left = compose.onNodeWithTag("line-1-10").top()
    compose.runOnIdle {
      scene.timelines.held = kotlinx.coroutines.CompletableDeferred()
      scene.timelines.show(*(before + photo(1, kind = AssetKind.Video, favorite = true) + after).toTypedArray())
    }
    compose.waitForIdle()
    assertEquals("while it is read again", left, compose.onNodeWithTag("line-1-10").top(), 1f)
    compose.runOnIdle { scene.timelines.held!!.complete(Unit) }
    compose.waitForIdle()
    assertEquals(row(1), scene.stage.opened?.row)
    assertEquals(left, compose.onNodeWithTag("line-1-10").top(), 1f)
    compose.onNodeWithTag("line-1-0").assertTextEquals("a favorite")
    assertEquals("the same video", 1, clips.made.size)
    assertEquals(0, clips.made.single().released)
  }

  @Test fun `a photo that comes after it leaves the details where they are, and the video on its frame`() = assertStaysWhile(emptyList(), listOf(photo(2), photo(3)))

  @Test fun `so does one that comes before it`() = assertStaysWhile(listOf(photo(3)), listOf(photo(2)))

  @Test fun `so does one that goes`() = assertStaysWhile(emptyList(), emptyList())

  @Test
  fun `a video waits on its frame, and plays on once the details are closed`() {
    show()
    assertTrue(clips.made.single().playing)
    drag(-60f, lift = false)
    assertFalse("from the first move", clips.made.single().playing)
    touch { up() }
    compose.waitForIdle()
    assertEquals("the same video", 1, clips.made.size)
    back()
    assertTrue(clips.made.single().playing)
  }

  @Test
  fun `however its page is scrolled, it stays the same video`() {
    show(film, photo(2))
    flick(-160f)
    // At the end of its own fling the scroller tells the pager around it.
    flick(-300f, from = .9f)
    flick(300f, from = .3f)
    drag(-300f, from = .9f)
    flick(300f, from = .3f)
    assertAtStop()
    val whole = picture.size
    flick(160f)
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    assertEquals(whole, picture.size)
    assertEquals(1, clips.made.size)
    assertEquals(0, clips.made.single().released)
    assertTrue(clips.made.single().playing)
  }

  @Test
  fun `a video swiped to waits on its first frame, and plays once the details are closed`() {
    show(photo(1), photo(2, kind = AssetKind.Video))
    flick(-160f)
    sideways(forward = true)
    val clip = clips.made.single()
    assertFalse(clip.playing)
    assertEquals("moved up with its page", window.height / 3 + 24 * dp, picture.bottom, 2f)
    back()
    assertTrue(clip.playing)
  }

  // ---- around it

  @Test
  fun `the bars make way for a round button, and come back as they were`() {
    show(photo(1), photo(2, kind = AssetKind.Video))
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    val usual = bounds("viewer-back")
    flick(-160f)
    compose.onNodeWithTag("viewer-back").assertDoesNotExist()
    compose.onNodeWithTag("viewer-menu").assertDoesNotExist()
    assertEquals("in the same place", usual, bounds("viewer-details-back"))
    compose.onNodeWithTag("viewer-details-strip").assertExists()
    back()
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    compose.onNodeWithTag("viewer-details-back").assertDoesNotExist()
    // Away before, they stay away.
    touch { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    flick(-160f)
    back()
    compose.onNodeWithTag("viewer-back").assertDoesNotExist()
  }

  @Test
  fun `the round button goes back to the picture, also from far below`() {
    show()
    val whole = picture
    flick(-160f)
    drag(-300f, from = .9f)
    compose.onNodeWithTag("viewer-details-back").performClick()
    compose.waitForIdle()
    assertClosed(whole)
  }

  @Test
  fun `made again, the window has them open where they were`() {
    val restoration = StateRestorationTester(compose)
    restoration.setContent(content(Phone))
    open(film, photo(2), photo(3))
    flick(-160f)
    drag(-200f, from = .9f)
    val left = compose.onNodeWithTag("line-1-10").top()
    sideways(forward = true)
    drag(-120f, from = .9f)
    val second = compose.onNodeWithTag("line-2-10").top()
    restoration.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertEquals(second, compose.onNodeWithTag("line-2-10").top(), 2f)
    sideways(forward = false)
    assertEquals("its neighbour too", left, compose.onNodeWithTag("line-1-10").top(), 2f)
  }

  @Test
  fun `a field that is written in is above the keyboard`() {
    keyboard = 0.dp
    show()
    flick(-160f)
    val field = compose.onNodeWithTag("field-1")
    assertTrue("it would be behind it", bounds("field-1").bottom > window.height - 350 * dp)
    field.performClick()
    keyboard = 350.dp
    compose.waitForIdle()
    assertTrue("${bounds("field-1")}", bounds("field-1").bottom <= window.height - 350 * dp + 1)
  }

  @Test
  fun `a field that is written in is left when the next picture comes, which saves it`() {
    show(film, photo(2))
    flick(-160f)
    compose.onNodeWithTag("field-1").performClick()
    compose.onNodeWithTag("field-1").assertIsFocused()
    sideways(forward = true, at = .7f)
    assertEquals(row(2), scene.stage.opened?.row)
    compose.onNodeWithTag("field-1").assertIsNotFocused()
  }

  @Test
  fun `with reduced motion a button moves the page at once, and a finger still pulls it`() {
    policy = MotionPolicy.Reduced
    show()
    val whole = picture
    // A video opens without its bars.
    touch { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag("menu:OpenInfo").performClick()
    repeat(4) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(window.height / 3, details, 1.5f)
    compose.mainClock.autoAdvance = true
    back()
    drag(-100f, lift = false)
    assertEquals(whole.top - 100 * dp, picture.top, 2f)
  }

  @Test
  fun `a screen reader is told that the details are a pane of their own`() {
    show()
    flick(-160f)
    compose.onNodeWithTag("viewer-details").assert(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Details"))
  }
}
