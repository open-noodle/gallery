package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CastPhase
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.api.CastState
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The viewer over the locked folder: what it offers there, and that nothing of the folder outlasts its closing. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
class LockedViewerTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene
  private val casting = FakeCasting()
  private val clips = FakeClips()

  private fun secret(n: Long, kind: AssetKind = AssetKind.Image, stack: de.opennoodle.gallery.core.model.RemoteId? = null, motion: Boolean = false) =
    photo(n, kind = kind, visibility = AssetVisibility.Locked, stack = stack, motion = motion)

  private fun window(vararg photos: AssetDetails, open: Boolean = true, then: Scene.() -> Unit) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember {
          Scene(scope, casting, clips).also {
            scene = it
            it.locked.value = open
          }
        }
        ViewerOverlay(made.stage, { made.covers = it })
        SlideshowOverlay(made.stage, { })
      }
    }
    compose.runOnIdle {
      // Everything a slice may handle, so that what is missing is held back for the folder's sake.
      scene.actions.also = ViewerAction.entries.toSet()
      scene.timelines.show(*photos)
      scene.then()
    }
    compose.waitForIdle()
  }

  private fun show(vararg photos: AssetDetails) = window(*photos) { stage.open(TimelineScope.Locked, row(1)) }

  /** As [de.opennoodle.gallery.core.db.DatabaseTimelines] does it: the list does not empty, it is as if it had not been read yet. */
  private fun close() {
    compose.runOnIdle {
      scene.timelines.state.value = TimelineState.Loading
      scene.locked.value = false
    }
    compose.waitForIdle()
  }

  @Test
  fun `the folder closing closes the viewer at once`() {
    show(secret(1), secret(2))
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    close()
    assertNull(scene.stage.opened)
    compose.onNodeWithTag("viewer").assertDoesNotExist()
    // Opened anew, the folder begins with its grid.
    compose.runOnIdle {
      scene.timelines.show(secret(1), secret(2))
      scene.locked.value = true
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer").assertDoesNotExist()
  }

  @Test
  fun `the folder closing ends its slideshow and the viewer beneath`() {
    compose.mainClock.autoAdvance = false
    window(secret(1), secret(2)) {
      stage.open(TimelineScope.Locked, row(1))
      stage.play(TimelineScope.Locked, row(1))
    }
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    compose.onNodeWithTag("slideshow").assertExists()
    compose.runOnUiThread {
      scene.timelines.state.value = TimelineState.Loading
      scene.locked.value = false
    }
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    assertNull(scene.stage.show)
    assertNull(scene.stage.opened)
    compose.onNodeWithTag("slideshow").assertDoesNotExist()
    compose.onNodeWithTag("viewer").assertDoesNotExist()
  }

  @Test
  fun `the folder closing leaves a viewer over other photos alone`() {
    window(photo(1), photo(2)) { stage.open(TimelineScope.Main(), row(1)) }
    compose.runOnIdle { scene.locked.value = false }
    compose.onNodeWithTag("viewer").assertIsDisplayed()
  }

  /** On a clock that the test moves: a slideshow that did come back would never be idle. */
  @Test
  fun `after the process died no locked photo comes back, not even once the folder is open again`() {
    compose.mainClock.autoAdvance = false
    window(secret(1), secret(2), open = false) {
      stage.restoreShow(OpenShow(TimelineScope.Locked, row(1), seed = 1))
      stage.restore(OpenPhoto(TimelineScope.Locked, row(1), ViewerOrigin.Locked))
    }
    assertNull(scene.stage.opened)
    assertNull(scene.stage.show)
    compose.runOnUiThread { scene.locked.value = true }
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    compose.onNodeWithTag("viewer").assertDoesNotExist()
    compose.onNodeWithTag("slideshow").assertDoesNotExist()
  }

  @Test
  fun `turned, the window shows the photo again while the folder is open`() {
    window(secret(1), secret(2)) { stage.restore(OpenPhoto(TimelineScope.Locked, row(2), ViewerOrigin.Locked)) }
    assertEquals(row(2), scene.stage.opened?.row)
    compose.onNodeWithTag("viewer").assertIsDisplayed()
  }

  @Test
  fun `nothing locked opens while the folder is closed`() {
    compose.mainClock.autoAdvance = false
    window(secret(1), open = false) {
      stage.open(TimelineScope.Locked, row(1))
      stage.play(TimelineScope.Locked)
    }
    assertNull(scene.stage.opened)
    assertNull(scene.stage.show)
  }

  private fun tags(prefix: String) = compose.onAllNodes(SemanticsMatcher(prefix) { it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith(prefix) }, useUnmergedTree = true)
    .fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }

  /** Not casting, a page of what is wrong, a link, the browser, a download, an album, an edit, a favorite. */
  @Test
  fun `it offers sharing, the details, a slideshow, leaving the folder and deleting, and nothing else`() {
    val stack = id("stack")
    window(secret(1, stack = stack, motion = true)) {
      timelines.stacks[stack] = listOf(photo(1), photo(5))
      stage.open(TimelineScope.Locked, row(1))
    }
    assertEquals(listOf("bar:Share"), tags("bar:"))
    for (one in listOf("viewer-favorite", "viewer-motion", "viewer-spatial", "viewer-text-button", "viewer-stack")) compose.onNodeWithTag(one).assertDoesNotExist()
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.waitForIdle()
    assertEquals(listOf("menu:OpenInfo", "menu:Slideshow", "menu:RemoveFromLockedFolder", "menu:Delete"), tags("menu:"))
  }

  @Test
  fun `deleting is asked about first, because it is for good`() {
    show(secret(1), secret(2))
    fun delete() {
      compose.onNodeWithTag("viewer-menu").performClick()
      compose.onNodeWithTag("menu:Delete").performClick()
      compose.waitForIdle()
    }
    delete()
    assertTrue("only asked", scene.actions.acts.isEmpty())
    compose.onNodeWithTag("other").performClick()
    compose.waitForIdle()
    assertTrue("and not wanted", scene.actions.acts.isEmpty())
    delete()
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(listOf(ViewerAct.Menu(ViewerAction.Delete) to row(1)), scene.actions.acts.map { it.first to it.second.ref.row })
  }

  @Test
  fun `a question about a photo that went meanwhile is not one about the next`() {
    show(secret(1), secret(2))
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:Delete").performClick()
    compose.waitForIdle()
    compose.runOnIdle { scene.timelines.show(secret(2)) }
    compose.waitForIdle()
    assertEquals(row(2), scene.stage.opened?.row)
    compose.onNodeWithTag("confirm").assertDoesNotExist()
  }

  @Test
  fun `a television that is connected gets none of it, and videos play here`() {
    casting.state.value = CastState(CastPhase.Connected, CastReceiver("tv", "Living room"))
    show(secret(1, AssetKind.Video), secret(2))
    assertTrue("nothing locked leaves for a television", casting.shown.isEmpty())
    assertNotNull(clips.made.singleOrNull())
    assertTrue(clips.made.single().playing)
  }

  @Test
  fun `its slideshow is on no television either`() {
    casting.state.value = CastState(CastPhase.Connected, CastReceiver("tv", "Living room"))
    compose.mainClock.autoAdvance = false
    window(secret(1), secret(2)) { stage.play(TimelineScope.Locked) }
    repeat(10) { compose.mainClock.advanceTimeByFrame() }
    compose.onNodeWithTag("slideshow").assertExists()
    assertTrue(casting.shown.isEmpty())
  }

  private var detailsOf by mutableStateOf(photo(1))
  private val details = FakeDetails(troubleshooting = true).apply {
    info.value = info(albums = listOf(album("Summer")))
    people = listOf(Person(PersonRef(id("ann")), "Ann"))
    tags = PhotoTags.Known(listOf(Tag(id("beach"), "beach")))
    canSearchTags = true
  }

  private fun showDetails(photo: AssetDetails) {
    detailsOf = photo
    compose.setContent { Window { Column(Modifier.verticalScroll(rememberScrollState())) { PhotoDetails(detailsOf, details) } } }
    compose.waitForIdle()
  }

  /** Everything in the details that leads somewhere, or hands something on. */
  private val leads = listOf("map-card", "details-view-in-map", "details-edit-location", "details-troubleshoot")

  private fun tapAll() {
    for (text in listOf("Ann", "beach", "Summer")) compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().performClick()
    compose.waitForIdle()
  }

  /** A page would stay when the folder locks, and the map keeps what it drew on the disk: both tell of the photo. */
  @Test
  fun `the details of a locked photo tell what it is and lead nowhere`() {
    showDetails(secret(1))
    compose.onNodeWithText("Berlin", substring = true).assertExists()
    for (tag in leads) compose.onNodeWithTag(tag).assertDoesNotExist()
    for (text in listOf("Ann", "beach", "Summer")) compose.onNode(hasClickAction() and isEnabled() and (hasText(text) or hasAnyDescendant(hasText(text)))).assertDoesNotExist()
    tapAll()
    assertEquals(emptyList<Any>(), details.opened + details.searched + details.places + details.locating)
    // The same details of any other photo, or the taps would prove nothing.
    compose.runOnIdle { detailsOf = photo(1) }
    compose.waitForIdle()
    for (tag in leads) compose.onNodeWithTag(tag).assertExists()
    tapAll()
    assertEquals(2, details.opened.size)
    assertEquals(listOf("beach"), details.searched.map { it.value })
  }

  /** Also for a row that forgets to ask. */
  @Test
  fun `whatever the details of a locked photo ask for, nothing opens`() {
    val locked = LockedDetails(details)
    locked.open(Route.Troubleshoot(row(1)))
    locked.searchTag(Tag(id("beach"), "beach"))
    locked.viewPlace(GeoPoint(52.52, 13.405))
    assertFalse(locked.canOpen(Route.LockedFolder))
    assertEquals(emptyList<Any>(), details.opened + details.searched + details.places)
  }

  @Test
  fun `a locked photo without a place is offered no map to choose one on`() {
    details.info.value = info(exif(at = null))
    showDetails(secret(1))
    compose.onNodeWithTag("details-add-location").assertDoesNotExist()
    compose.runOnIdle { detailsOf = photo(1) }
    compose.onNodeWithTag("details-add-location").assertExists()
  }

  /** The clipboard outlasts the folder, and other apps read it. */
  @Test
  fun `nothing in the details of a locked photo is copied by a long press`() {
    // The description is a field to write in, where a long press selects.
    val copies = SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick) and hasTestTag("details-description").not()
    showDetails(secret(1))
    compose.onAllNodes(copies, useUnmergedTree = true).assertCountEquals(0)
    compose.runOnIdle { detailsOf = photo(1) }
    compose.waitForIdle()
    assertTrue(compose.onAllNodes(copies, useUnmergedTree = true).fetchSemanticsNodes().size > 3)
  }

  @Test
  fun `what the window before left of a locked photo goes when the folder closed meanwhile`() {
    val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val picture = KeptPicture()
    val clip = FakeClip()
    val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    compose.runOnUiThread {
      val kept = KeptClip(work)
      picture.put(KeptPicture.Kept(row(1), bitmap, 0))
      kept.put(KeptClip.Kept(clip, secret(1).ref, original = false, muted = false, waits = false))
      Scene(work, kept = kept, keptPicture = picture).stage.restore(OpenPhoto(TimelineScope.Locked, row(1), ViewerOrigin.Locked))
    }
    work.cancel()
    assertTrue("its picture", bitmap.isRecycled)
    assertEquals("and its video", 1, clip.released)
  }

  /** Nothing is composed while the app is away: what was there hears that it is back before it goes. */
  @Test
  fun `back from a screen that was off, a locked video makes no sound`() {
    show(secret(1, AssetKind.Video), secret(2))
    val clip = clips.made.single()
    assertTrue(clip.playing)
    compose.mainClock.autoAdvance = false
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    assertFalse(clip.playing)
    compose.runOnUiThread {
      scene.timelines.state.value = TimelineState.Loading
      scene.locked.value = false
    }
    val before = clip.asked.size
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    assertFalse("${clip.asked}", "play" in clip.asked.drop(before))
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    assertFalse("${clip.asked}", "play" in clip.asked.drop(before))
    assertEquals(1, clip.released)
  }

  @Test
  fun `nor does one of its slideshow`() {
    compose.mainClock.autoAdvance = false
    window(secret(1, AssetKind.Video), secret(2)) { stage.play(TimelineScope.Locked, row(1)) }
    repeat(20) { compose.mainClock.advanceTimeByFrame() }
    val clip = clips.made.single()
    assertTrue(clip.playing)
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    assertFalse(clip.playing)
    compose.runOnUiThread { scene.locked.value = false }
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    assertFalse("${clip.asked}", clip.playing)
  }
}
