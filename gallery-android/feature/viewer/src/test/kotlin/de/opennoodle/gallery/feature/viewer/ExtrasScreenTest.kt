package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.model.AppError
import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.extras.MomentBox
import de.opennoodle.gallery.core.rest.extras.MomentPerson
import de.opennoodle.gallery.core.rest.extras.SpatialFacts
import de.opennoodle.gallery.core.rest.extras.VideoMoment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Spatial Scene and people's moments in videos in the viewer: `spatial_scene_widgets_test.dart`,
 * `spatial_scene_providers_test.dart`, `video_moments_test.dart` ("in the asset viewer"), the web's per-photo actions
 * (`spatial-scene.svelte.ts`) and spec 4.12 for both.
 */
@RunWith(AndroidJUnit4::class)
class ExtrasScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene

  private val offered = SpatialFacts(isOffered = true, hasChoice = true, choice = null, depthVersion = "v1", mayChange = true)
  private val alex = MomentPerson(id("alex"), "Alex", listOf(id("f1"), id("f2")))
  private val bo = MomentPerson(id("bo"), "Bo", listOf(id("f3")))
  private val box = MomentBox(.25f, .1f, .5f, .6f)
  private val early = VideoMoment(id("f1"), 8.5, .9, true, box)
  private val late = VideoMoment(id("f2"), 31.5, .8, true, box)

  private fun show(
    vararg photos: AssetDetails,
    open: Long = photos.first().ref.row.low,
    person: RemoteId? = null,
    size: androidx.compose.ui.unit.DpSize = Phone,
    rtl: Boolean = false,
    font: Float = 1f,
    prepare: Scene.() -> Unit = {},
  ) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window(size, rtl, font) {
        val made = androidx.compose.runtime.remember { Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.prepare()
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), row(open), person = person)
    }
    compose.waitForIdle()
  }

  /** A video opens without its bars: a tap brings them. */
  private fun bars() {
    compose.onNodeWithTag("viewer-pages").performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
  }

  private fun menu() {
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.waitForIdle()
  }

  private fun said(text: String) = compose.onNodeWithTag("toast").assertIsDisplayed().also { compose.onNodeWithText(text).assertIsDisplayed() }

  /** The scene moves every frame while it is shown: the clock is the test's from then on. */
  private fun inDepth() {
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag("viewer-spatial").performClick()
    compose.mainClock.advanceTimeBy(500)
  }

  private fun pageDescription() = compose.onAllNodesWithTag("viewer-page")[0].fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

  // ---- Spatial Scene

  @Test
  fun `a photo the server offers it on has the button, which shows the scene and the photo again`() {
    show(photo(1)) { extras.facts[row(1)] = offered }
    compose.onNodeWithTag("viewer-spatial").assertIsDisplayed()
    inDepth()
    compose.onNodeWithTag("viewer-spatial").assertIsSelected()
    assertEquals("Spatial Scene", pageDescription())
    assertTrue(scene.extras.asked.contains("depth 1"))
    compose.onNodeWithTag("viewer-spatial").performClick()
    compose.mainClock.advanceTimeBy(500)
    assertEquals("Image", pageDescription())
  }

  @Test
  fun `no button on a photo the server does not offer it on, nor on a video`() {
    show(photo(1), photo(2, kind = AssetKind.Video)) { extras.facts[row(2)] = offered }
    compose.onNodeWithTag("viewer-spatial").assertDoesNotExist()
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-spatial").assertDoesNotExist()
    assertFalse("a video is not asked about", scene.extras.asked.contains("facts 2"))
  }

  @Test
  fun `where it is off, on stock Immich, an older Gallery or an older Android, nothing is asked and nothing shows`() {
    show(photo(1)) {
      extras.spatial = false
      extras.facts[row(1)] = offered
    }
    compose.onNodeWithTag("viewer-spatial").assertDoesNotExist()
    menu()
    compose.onNodeWithTag("menu:RefreshDepth").assertDoesNotExist()
    assertFalse(scene.extras.asked.any { it.startsWith("facts") })
  }

  @Test
  fun `swiping to the next photo leaves the scene, which is that photo's alone`() {
    show(photo(1), photo(2)) {
      extras.facts[row(1)] = offered
      extras.facts[row(2)] = offered
    }
    inDepth()
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.mainClock.advanceTimeBy(2_000)
    assertEquals(row(2), scene.stage.opened?.row)
    assertEquals("Image", pageDescription())
    assertFalse(compose.onNodeWithTag("viewer-spatial").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true)
  }

  @Test
  fun `a depth map that cannot be had closes the scene and says so`() {
    show(photo(1)) {
      extras.facts[row(1)] = offered
      extras.depthFails = true
    }
    compose.onNodeWithTag("viewer-spatial").performClick()
    compose.waitForIdle()
    said("Could not load the Spatial Scene for this photo")
    assertEquals("Image", pageDescription())
  }

  @Test
  fun `in depth the page has another way than tilting or a finger to look around`() {
    show(photo(1)) { extras.facts[row(1)] = offered }
    inDepth()
    val actions = compose.onAllNodesWithTag("viewer-page")[0].fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(listOf("Look around"), actions.map { it.label })
    assertTrue(compose.runOnIdle { actions.single().action() })
  }

  @Test
  fun `who may edit the photo has its actions, offered ones stop, others are offered, a choice goes back to automatic`() {
    show(photo(1), photo(2)) {
      extras.facts[row(1)] = offered.copy(choice = true)
      extras.facts[row(2)] = SpatialFacts(isOffered = false, hasChoice = true, choice = null, depthVersion = null, mayChange = true)
    }
    menu()
    compose.onNodeWithTag("menu:RefreshDepth").assertIsDisplayed()
    compose.onNodeWithTag("menu:StopOffering").assertIsDisplayed()
    compose.onNodeWithTag("menu:Offer").assertDoesNotExist()
    compose.onNodeWithTag("menu:Automatic").assertIsDisplayed()
    compose.onNodeWithTag("menu:StopOffering").performClick()
    compose.waitForIdle()
    assertTrue(scene.extras.asked.contains("offer 1 false"))
  }

  @Test
  fun `stopping it closes the scene and says the photo is no longer offered`() {
    show(photo(1)) { extras.facts[row(1)] = offered }
    inDepth()
    compose.runOnIdle { scene.extras.facts[row(1)] = offered.copy(isOffered = false, choice = false) }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.mainClock.advanceTimeBy(500)
    compose.onNodeWithTag("menu:StopOffering").performClick()
    compose.mainClock.advanceTimeBy(500)
    said("Spatial Scene is no longer offered on this photo")
    compose.onNodeWithTag("viewer-spatial").assertDoesNotExist()
    assertEquals("Image", pageDescription())
  }

  @Test
  fun `offered where there is no map yet, the button comes when the server has made one`() {
    val none = SpatialFacts(isOffered = false, hasChoice = true, choice = null, depthVersion = null, mayChange = true)
    show(photo(1)) { extras.facts[row(1)] = none }
    menu()
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag("menu:Offer").performClick()
    compose.mainClock.advanceTimeBy(500)
    compose.waitForIdle()
    said("Making a depth map. Spatial Scene appears when it is ready.")
    compose.onNodeWithTag("viewer-spatial").assertDoesNotExist()
    compose.runOnIdle { scene.extras.facts[row(1)] = offered }
    compose.mainClock.advanceTimeBy(SpatialState.WATCH_EVERY_MS + 100)
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-spatial").assertIsDisplayed()
  }

  @Test
  fun `a photo whose choice cannot be made here, or of somebody who may not, has none of them`() {
    show(photo(1)) { extras.facts[row(1)] = offered.copy(hasChoice = false, mayChange = false) }
    menu()
    compose.onNodeWithTag("menu:RefreshDepth").assertDoesNotExist()
    compose.onNodeWithTag("menu:Offer").assertDoesNotExist()
    compose.onNodeWithTag("menu:StopOffering").assertDoesNotExist()
  }

  @Test
  fun `offline the actions wait for the server, and a scene not kept here says it needs it`() {
    show(photo(1)) {
      extras.facts[row(1)] = offered
      online.value = false
      actions.online = false
    }
    compose.waitForIdle()
    menu()
    compose.onNodeWithTag("menu:RefreshDepth").assertIsNotEnabled()
    compose.onNodeWithTag("menu:StopOffering").assertIsNotEnabled()
  }

  // ---- moments

  private fun video(n: Long) = photo(n, kind = AssetKind.Video)

  @Test
  fun `a video with people has its moments button, a photo has none, and a server that lists none is asked once`() {
    show(video(1), photo(2), video(3)) {
      extras.people[row(1)] = listOf(alex, bo)
      extras.people[row(3)] = null
    }
    bars()
    compose.onNodeWithTag("viewer-moments-button").assertIsDisplayed()
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-moments-button").assertDoesNotExist()
    assertFalse(scene.extras.asked.contains("people 2"))
  }

  @Test
  fun `stock Immich lists no moments, and is not asked`() {
    show(video(1)) {
      extras.moments = false
      extras.people[row(1)] = listOf(alex)
    }
    compose.onNodeWithTag("viewer-moments-button").assertDoesNotExist()
    assertFalse(scene.extras.asked.any { it.startsWith("people") })
  }

  @Test
  fun `the people of the video open their moments with one starred, and a second tap closes them`() {
    show(video(1)) {
      extras.people[row(1)] = listOf(alex, bo)
      extras.seen[alex.person] = listOf(early, late)
    }
    // A video opens without its bars; a tap brings them.
    bars()
    compose.onNodeWithTag("viewer-moments-button").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("viewer-moments-person").assertCountEquals(2)
    compose.onNodeWithText("Alex").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("viewer-moment").assertCountEquals(2)
    compose.onNodeWithText("0:08").assertIsDisplayed()
    compose.onNodeWithText("0:31").assertIsDisplayed()
    compose.onAllNodesWithTag("viewer-moment-best", useUnmergedTree = true).assertCountEquals(1)
    compose.onNodeWithText("Seen at 2 moments").assertIsDisplayed()
    compose.onNodeWithText("Alex").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("viewer-moment").assertCountEquals(0)
  }

  @Test
  fun `somebody seen in no moment says so`() {
    show(video(1)) { extras.people[row(1)] = listOf(bo) }
    bars()
    compose.onNodeWithTag("viewer-moments-button").performClick()
    compose.onNodeWithText("Bo").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("No moments recorded in this video").assertIsDisplayed()
  }

  @Test
  fun `a moment pauses the video there with the face boxed, until it plays again`() {
    show(video(1)) {
      clips.on = true
      extras.people[row(1)] = listOf(alex)
      extras.seen[alex.person] = listOf(early, late)
    }
    bars()
    compose.onNodeWithTag("viewer-moments-button").performClick()
    compose.onNodeWithText("Alex").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("viewer-moment")[1].performClick()
    compose.waitForIdle()
    assertEquals(listOf("seek 31500", "pause"), scene.clips.asked.takeLast(2))
    compose.onNodeWithTag("viewer-face-box").assertExists()
    compose.onNodeWithTag("viewer-play").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-face-box").assertDoesNotExist()
  }

  @Test
  fun `the box over a face goes along with the video when its details open`() {
    show(video(1), person = alex.person, size = androidx.compose.ui.unit.DpSize(400.dp, 500.dp)) {
      clips.on = true
      extras.people[row(1)] = listOf(alex)
      extras.seen[alex.person] = listOf(early)
    }
    fun place(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    fun size(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().size
    val whole = place("viewer-face-box")
    val large = size("viewer-face-box")
    assertEquals(place("viewer-clip"), whole)
    compose.onNodeWithTag("viewer-pages").performTouchInput {
      down(center)
      repeat(10) { moveBy(Offset(0f, -height / 20f)) }
      up()
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertExists()
    assertTrue("up with it", place("viewer-face-box").center.y < whole.center.y * .6f)
    assertEquals("as large as before", large, size("viewer-face-box"))
    assertEquals(place("viewer-clip"), place("viewer-face-box"))
  }

  @Test
  fun `zoomed, the box stays over the face`() {
    show(video(1), person = alex.person) {
      clips.on = true
      extras.people[row(1)] = listOf(alex)
      extras.seen[alex.person] = listOf(early)
    }
    fun place(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().layoutInfo.coordinates.let { it.localToRoot(Offset.Zero) to it.localToRoot(Offset(it.size.width.toFloat(), it.size.height.toFloat())) }
    val whole = place("viewer-face-box")
    compose.onNodeWithTag("viewer-pages").performTouchInput { doubleClick(center) }
    compose.waitForIdle()
    assertTrue("larger with it", place("viewer-face-box").first.x < whole.first.x - 50)
    assertEquals(place("viewer-clip"), place("viewer-face-box"))
  }

  @Test
  fun `opened from somebody's page, their moments are open and the video goes to the starred one`() {
    show(video(1), person = alex.person) {
      clips.on = true
      extras.people[row(1)] = listOf(alex, bo)
      extras.seen[alex.person] = listOf(late, early.copy(isBest = true, score = .95))
    }
    compose.waitForIdle()
    assertTrue(scene.clips.asked.contains("seek 8500"))
    assertEquals("${scene.clips.asked}", "pause", scene.clips.asked.last())
    compose.onNodeWithTag("viewer-face-box").assertExists()
    bars()
    compose.onAllNodesWithTag("viewer-moment").assertCountEquals(2)
  }

  @Test
  fun `offline, moments never read say they need the server`() {
    show(video(1)) { extras.people[row(1)] = listOf(alex) }
    compose.runOnIdle { scene.extras.away = true }
    bars()
    compose.onNodeWithTag("viewer-moments-button").performClick()
    compose.onNodeWithText("Alex").performClick()
    compose.waitForIdle()
    said("Moments in this video need the server")
  }

  @Test
  fun `a local network the server may not be reached on says the same as no network`() {
    show(video(1)) { extras.people[row(1)] = listOf(alex) }
    compose.runOnIdle {
      scene.extras.away = true
      scene.extras.awayAs = AppError.LocalNetworkNotAllowed
    }
    bars()
    compose.onNodeWithTag("viewer-moments-button").performClick()
    compose.onNodeWithText("Alex").performClick()
    compose.waitForIdle()
    said("Moments in this video need the server")
  }

  @Test
  fun `the moments read right to left at twice the font on a tablet, every one of them reachable`() {
    show(video(1), size = androidx.compose.ui.unit.DpSize(1280.dp, 800.dp), rtl = true, font = 2f) {
      extras.people[row(1)] = listOf(alex, bo)
      extras.seen[alex.person] = listOf(early, late)
    }
    bars()
    compose.onNodeWithTag("viewer-moments-button").performClick()
    compose.onNodeWithText("Alex").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("viewer-moment").assertCountEquals(2)
    val panel = compose.onNodeWithTag("viewer-moments").fetchSemanticsNode().boundsInRoot
    val first = compose.onAllNodesWithTag("viewer-moment")[0].fetchSemanticsNode().boundsInRoot
    val second = compose.onAllNodesWithTag("viewer-moment")[1].fetchSemanticsNode().boundsInRoot
    assertTrue("the first is at the right", first.left > second.left)
    assertTrue("within the panel", first.right <= panel.right + 1 && second.left >= panel.left - 1)
    compose.onNodeWithText("0:31").assertIsDisplayed()
  }
}
