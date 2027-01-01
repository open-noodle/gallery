package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.image.ImagePurpose
import androidx.activity.ComponentActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.model.RowKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `asset_viewer.page.dart`, `bottom_bar_test.dart`, `viewer_top_app_bar.widget.dart`, offline and the viewer's actions. */
@RunWith(AndroidJUnit4::class)
class ViewerScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var scene: Scene

  private val casting = FakeCasting()
  private var clips: ClipSources = ClipSources.None

  private fun show(
    vararg photos: de.opennoodle.gallery.core.api.AssetDetails, open: Long = photos.first().ref.row.low, origin: ViewerOrigin = ViewerOrigin.Main, fromTile: Boolean = true,
    within: TimelineScope = TimelineScope.Main(), prepare: Scene.() -> Unit = {},
  ) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = androidx.compose.runtime.remember { Scene(scope, casting, clips).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.prepare()
      scene.timelines.show(*photos)
      val places = scene.places
      scene.stage.open(within, row(open), if (fromTile) ({ places }) else ({ null }), origin)
    }
    compose.waitForIdle()
  }

  private fun back() {
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  /** The viewer as it comes back after the window was made again or the process restarted: [saved], over [photos], its grid there. */
  private fun restore(vararg photos: de.opennoodle.gallery.core.api.AssetDetails, saved: OpenPhoto) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = androidx.compose.runtime.remember { Scene(scope, casting, clips).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.timelines.show(*photos)
      val places = scene.places
      scene.stage.restore(saved)
      scene.stage.attach(saved.scope) { places }
    }
    compose.waitForIdle()
  }

  @Test
  fun `a viewer restored on a photo its list no longer has closes, and shows no other photo`() {
    restore(photo(1), photo(2), saved = OpenPhoto(TimelineScope.Main(), RowKey(7, 7), ViewerOrigin.Main))
    assertNull(scene.stage.opened)
    compose.onNodeWithTag("viewer").assertDoesNotExist()
    assertTrue("no photo was shown in its place: ${scene.places.hiddenSeen}", scene.places.hiddenSeen.filterNotNull().isEmpty())
  }

  @Test
  fun `a viewer restored on a photo its list has opens on it`() {
    restore(photo(1), photo(2), saved = OpenPhoto(TimelineScope.Main(), row(2), ViewerOrigin.Main))
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertEquals(row(2), scene.places.hidden)
  }

  @Test
  fun `a photo opened by a tap that its list lacks opens where it did before`() {
    show(photo(1), photo(2), open = 7)
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertEquals(row(1), scene.places.hidden)
  }

  private val restoration by lazy { StateRestorationTester(compose) }

  /** Like [show], in a window that [remade] can make again. */
  private fun showRemakeable(vararg photos: de.opennoodle.gallery.core.api.AssetDetails, open: Long) {
    restoration.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = androidx.compose.runtime.remember { Scene(scope, casting, clips).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.timelines.show(*photos)
      val places = scene.places
      scene.stage.open(TimelineScope.Main(), row(open), { places })
    }
    compose.waitForIdle()
  }

  /** The window made again, as after a turn or a restart: the viewer comes back from what it saved, over [photos]. */
  private fun remade(vararg photos: de.opennoodle.gallery.core.api.AssetDetails) {
    val saved = compose.runOnIdle { scene.stage.opened!!.save() }
    restoration.emulateSavedInstanceStateRestore()
    compose.runOnIdle {
      scene.timelines.show(*photos)
      val places = scene.places
      val restored = OpenPhoto.restore(saved)
      scene.stage.restore(restored)
      scene.stage.attach(restored!!.scope) { places }
    }
    compose.waitForIdle()
  }

  @Test
  fun `a viewer made again opens on its photo, though photos came before it meanwhile`() {
    showRemakeable(photo(1), photo(2), photo(3), open = 2)
    assertEquals(row(2), scene.places.hidden)
    remade(photo(8), photo(9), photo(1), photo(2), photo(3))
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertEquals(row(2), scene.stage.opened?.row)
    assertTrue("no other photo was shown: ${scene.places.hiddenSeen}", scene.places.hiddenSeen.filterNotNull().all { it == row(2) })
  }

  @Test
  fun `a photo opened by a tap that its list lacks stays where it opened when the window is made again`() {
    showRemakeable(photo(1), photo(2), open = 7)
    assertEquals(row(1), scene.places.hidden)
    remade(photo(1), photo(2))
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertEquals(row(1), scene.places.hidden)
  }

  @Test
  fun `it opens out of its tile, covers what is beneath, and keeps that tile empty`() {
    show(photo(1), photo(2))
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertTrue("covers once it is there", scene.covers)
    assertEquals(row(1), scene.places.hidden)
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
  }

  /** The window as it is drawn now. */
  private fun shot(): IntArray {
    val view = compose.activity.window.decorView
    val b = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
    return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
  }

  @Test
  fun `while the tile's picture is on its way nothing of the viewer is drawn, and the tile stays where it was`() {
    compose.mainClock.autoAdvance = false
    var before = IntArray(0)
    // Drawn straight from the window: a capture would wait for the held picture.
    show(photo(1), photo(2)) {
      pictures.held = kotlinx.coroutines.CompletableDeferred()
      before = shot()
    }
    repeat(3) { compose.mainClock.advanceTimeByFrame() }
    assertNull("the tile is still drawn", scene.places.hidden)
    val now = compose.runOnUiThread { shot() }
    assertEquals("pixels the viewer drew, a stand-in for the picture", 0, now.indices.count { now[it] != before[it] })
    compose.runOnIdle { scene.pictures.held!!.complete(Unit) }
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    assertEquals(row(1), scene.places.hidden)
    assertTrue(scene.covers)
  }

  @Test
  fun `a photo whose pictures the server has not made yet opens from a link anyway`() {
    show(photo(1), fromTile = false, origin = ViewerOrigin.DeepLink) { pictures.missing = true }
    compose.onNodeWithTag("viewer").assertIsDisplayed()
  }

  @Test
  fun `before the first opening its parts are warmed up unseen, and it opens as before`() {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = androidx.compose.runtime.remember { Scene(scope).also { scene = it } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.mainClock.advanceTimeBy(3_000)
    compose.waitForIdle()
    assertTrue(compose.runOnIdle { scene.stage.isWarm })
    compose.onNodeWithTag("viewer-back").assertDoesNotExist()
    compose.onNodeWithTag("bar:Share").assertDoesNotExist()
    compose.runOnIdle {
      scene.timelines.show(photo(1))
      scene.stage.open(TimelineScope.Main(), row(1))
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
  }

  @Test
  fun `what the pages decoded is let go when the viewer closes`() {
    show(photo(1), photo(2), photo(3))
    val made = compose.runOnIdle { scene.pictures.made.toList() }
    assertTrue(made.isNotEmpty())
    back()
    assertTrue("${made.count { !it.isRecycled }} of ${made.size} kept", made.all { it.isRecycled })
  }

  @Test
  fun `back flies it home, and the tile is drawn again`() {
    show(photo(1), photo(2))
    back()
    assertNull(scene.stage.opened)
    assertNull(scene.places.hidden)
    compose.onNodeWithTag("viewer").assertDoesNotExist()
    assertEquals("the list it opened is closed", scene.timelines.opened, scene.timelines.closed)
  }

  @Test
  fun `closed at once for another page, the tile is drawn again`() {
    show(photo(1), photo(2))
    assertEquals(row(1), scene.places.hidden)
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer").assertDoesNotExist()
    assertNull(scene.places.hidden)
  }

  @Test
  fun `a link opened over it draws the tile again`() {
    show(photo(1), photo(2))
    assertEquals(row(1), scene.places.hidden)
    compose.runOnIdle { scene.stage.open(TimelineScope.RemoteAssets(emptyList()), row(2), origin = ViewerOrigin.DeepLink) }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertNull(scene.places.hidden)
  }

  @Test
  fun `a swipe goes to the next photo, which the cell under it follows`() {
    show(photo(1), photo(2), photo(3))
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertEquals(row(2), scene.stage.opened?.row)
    assertEquals(row(2), scene.places.hidden)
  }

  @Test
  fun `a tap hides the bars and another brings them, and a video opens without them`() {
    show(photo(1), photo(2, kind = AssetKind.Video))
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
    compose.onNodeWithTag("viewer-pages").performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.onNodeWithTag("viewer-back").assertDoesNotExist()
    compose.onNodeWithTag("viewer-pages").performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.onNodeWithTag("viewer-back").assertIsDisplayed()
  }

  @Test
  fun `a video opens with its controls hidden`() {
    show(photo(2, kind = AssetKind.Video), photo(1))
    compose.onNodeWithTag("viewer-back").assertDoesNotExist()
  }

  @Test
  fun `the viewer follows its photo when the list changes, and closes when it is empty`() {
    show(photo(1), photo(2), photo(3), open = 2)
    compose.runOnIdle { scene.timelines.show(photo(5), photo(4), photo(1), photo(2), photo(3)) }
    compose.waitForIdle()
    assertEquals(row(2), scene.stage.opened?.row)
    // The pages moved with it: the next one is the one after it now.
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertEquals(row(3), scene.stage.opened?.row)
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeRight() }
    compose.waitForIdle()
    compose.runOnIdle { scene.timelines.show(photo(5), photo(4), photo(1), photo(3)) }
    compose.waitForIdle()
    assertEquals("the one in its place", row(3), scene.stage.opened?.row)
    compose.runOnIdle { scene.timelines.state.value = TimelineState.Ready(list()) }
    compose.waitForIdle()
    assertNull(scene.stage.opened)
  }

  @Test
  fun `the owner shares, adds and deletes, and somebody else shares and adds to an album`() {
    show(photo(1), photo(2, owner = id("anna")))
    compose.onNodeWithTag("bar:Share").assertIsDisplayed()
    compose.onNodeWithTag("bar:Add").assertIsDisplayed()
    compose.onNodeWithTag("bar:Delete").performClick()
    compose.waitForIdle()
    assertEquals(ViewerAct.Bar(ViewerButton.Delete), scene.actions.acts.single().first)
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    compose.onNodeWithTag("bar:Share").assertIsDisplayed()
    compose.onNodeWithTag("bar:Delete").assertDoesNotExist()
    // `add_action_button.widget.dart`: Add is there for any photo on the server; archive and lock only for the owner.
    compose.onNodeWithTag("bar:Add").performClick()
    compose.onNodeWithTag("add:AddTo").assertIsDisplayed()
    compose.onNodeWithTag("add:Archive").assertDoesNotExist()
    compose.onNodeWithTag("add:MoveToLockedFolder").assertDoesNotExist()
  }

  @Test
  fun `archive sits under Add`() {
    show(photo(1))
    compose.onNodeWithTag("bar:Add").performClick()
    compose.onNodeWithTag("add:Archive").performClick()
    compose.waitForIdle()
    assertEquals(ViewerAct.Menu(ViewerAction.Archive), scene.actions.acts.single().first)
  }

  /**
   * Given the viewer's own photo on the server, when Add is tapped, then it offers the album-or-space picker, archive and the locked
   * folder, in that order (`add_action_button.widget.dart`); somebody else's photo has Add with the picker alone.
   */
  @Test
  fun `Add offers the album or space picker, archive and the locked folder`() {
    show(photo(1), photo(2, owner = id("anna")))
    compose.onNodeWithTag("bar:Add").performClick()
    val tags = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("viewer-add-list").not().and(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("viewer-add-list"))))
      .fetchSemanticsNodes().mapNotNull { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null } }.filter { it.startsWith("add:") }
    assertEquals(listOf("add:AddTo", "add:Archive", "add:MoveToLockedFolder"), tags)
    compose.onNodeWithTag("add:AddTo").performClick()
    compose.waitForIdle()
    assertEquals(ViewerAct.Menu(ViewerAction.AddTo), scene.actions.acts.single().first)
  }

  @Test
  fun `in the trash it restores, and deletes for good only once asked`() {
    show(photo(1, deleted = true), origin = ViewerOrigin.Trash)
    compose.onNodeWithTag("bar:Restore").assertIsDisplayed()
    compose.onNodeWithTag("bar:Add").assertDoesNotExist()
    compose.onNodeWithTag("bar:Delete").performClick()
    compose.waitForIdle()
    assertTrue("asked first", scene.actions.acts.isEmpty())
    // The shared confirmation, its verb in red: Cancel at the start.
    compose.onNodeWithTag("other").assertTextEquals("Cancel")
    compose.onNodeWithTag("confirm").assertTextEquals("Delete permanently").performClick()
    compose.waitForIdle()
    assertEquals(ViewerAct.Bar(ViewerButton.Delete), scene.actions.acts.single().first)
  }

  @Test
  fun `a heart makes it a favorite of the viewer`() {
    show(photo(1, owner = id("anna")))
    compose.onNodeWithTag("viewer-favorite").performClick()
    compose.waitForIdle()
    assertEquals(ViewerAct.Favorite(true), scene.actions.acts.single().first)
  }

  @Test
  fun `undo takes back what the message says was done`() {
    show(photo(1))
    var undone = false
    scene.actions.outcome = ActOutcome.Told("Moved to trash") {
      undone = true
      null
    }
    compose.onNodeWithTag("bar:Delete").performClick()
    compose.onNodeWithText("Moved to trash").assertIsDisplayed()
    compose.onNodeWithTag("toast-action").performClick()
    compose.waitForIdle()
    assertTrue(undone)
  }

  @Test
  fun `the slideshow starts at the open photo, over the viewer`() {
    show(photo(1), photo(2), open = 2) { actions.also = setOf(ViewerAction.Slideshow) }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:Slideshow").performClick()
    compose.waitForIdle()
    assertEquals(TimelineScope.Main(), scene.stage.show?.scope)
    assertEquals(row(2), scene.stage.show?.row)
    assertTrue("nothing went to the app", scene.actions.acts.isEmpty())
  }

  @Test
  fun `cast lists the screens, and once connected the screen follows the photo that is open`() {
    show(photo(1), photo(2)) { actions.also = setOf(ViewerAction.Cast) }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:Cast").performClick()
    compose.onNodeWithTag("cast-dialog").assertIsDisplayed()
    compose.onNodeWithText("Living room").performClick()
    compose.waitForIdle()
    assertTrue(casting.state.value.isConnected)
    compose.onNodeWithTag("cast-close").performClick()
    compose.waitForIdle()
    assertEquals(listOf(row(1)), casting.shown.map { it.ref.row })
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertEquals(listOf(row(1), row(2)), casting.shown.map { it.ref.row })
  }

  @Test
  fun `a video plays on where the network comes and goes, and one that could not be had is tried again`() {
    val made = FakeClips()
    clips = made
    show(photo(1, kind = AssetKind.Video, device = true))
    compose.waitForIdle()
    assertEquals(1, made.made.size)
    compose.runOnIdle { scene.online.value = false }
    compose.waitForIdle()
    compose.runOnIdle { scene.online.value = true }
    compose.waitForIdle()
    assertEquals("the same clip plays on", 1, made.made.size)
    // One that failed, as a stream does without the server, is opened again once it can be reached.
    compose.runOnIdle {
      made.made.single().fail()
      scene.online.value = false
    }
    compose.waitForIdle()
    compose.runOnIdle { scene.online.value = true }
    compose.waitForIdle()
    assertEquals(2, made.made.size)
  }

  @Test
  fun `while casting a video plays on the television and not here, with its controls`() {
    val made = FakeClips()
    clips = made
    casting.state.value = de.opennoodle.gallery.core.api.CastState(de.opennoodle.gallery.core.api.CastPhase.Connected, de.opennoodle.gallery.core.api.CastReceiver("tv", "Living room"))
    show(photo(1, kind = AssetKind.Video))
    compose.waitForIdle()
    assertEquals(listOf(row(1)), casting.shown.map { it.ref.row })
    assertTrue("nothing plays here", made.made.isEmpty())
    compose.onNodeWithTag("viewer-pages").performTouchInput { click(center) }
    compose.mainClock.advanceTimeBy(1_000)
    compose.onNodeWithTag("cast-controls").assertIsDisplayed()
  }

  @Test
  fun `a photo only this phone has is not cast, and that is said`() {
    casting.state.value = de.opennoodle.gallery.core.api.CastState(de.opennoodle.gallery.core.api.CastPhase.Connected, de.opennoodle.gallery.core.api.CastReceiver("tv", "Living room"))
    show(photo(1, remote = false, device = true))
    compose.onNodeWithText("Unable to cast an asset that is not uploaded to the server").assertIsDisplayed()
    assertTrue(casting.shown.isEmpty())
  }

  @Test
  fun `without the server there is nothing to cast to, and it says so`() {
    show(photo(1)) {
      actions.also = setOf(ViewerAction.Cast)
      actions.online = false
      online.value = false
    }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:Cast").assertIsNotEnabled()
  }

  @Test
  fun `the menu has what the app can do, and info opens the details`() {
    show(photo(1))
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:OpenInBrowser").assertIsDisplayed()
    compose.onAllNodesWithTag("menu:Slideshow").assertCountEquals(0)
    compose.onNodeWithTag("menu:OpenInfo").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-details").assertIsDisplayed()
    compose.onNodeWithText("IMG_1.jpg").assertIsDisplayed()
    back()
    compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    assertEquals("back closed the details, not the viewer", row(1), scene.stage.opened?.row)
  }

  /** The tops of the menu's entries, in their order on screen. */
  private fun entries(): List<Pair<String, Float>> = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("an entry") { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }.startsWith("menu:") })
    .fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] to it.boundsInRoot.top }.sortedBy { it.second }

  @Test
  fun `each entry of the menu has its icon, and what removes comes last, in red, after a line`() {
    val album = id("album")
    // Given a photo of the viewer's own album, which is on this phone too.
    show(photo(1, device = true), within = TimelineScope.Album(album), origin = ViewerOrigin.Other) {
      actions.places[TimelineScope.Album(album)] = ViewerPlace(album = de.opennoodle.gallery.core.api.ViewedAlbum(false, false))
      actions.deviceDeletion = true
    }
    // When the menu opens.
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.waitForIdle()
    // Then every entry has an icon.
    val shown = entries()
    assertEquals(shown.size, compose.onAllNodesWithTag("menu-icon", useUnmergedTree = true).fetchSemanticsNodes().size)
    // And removing from the album and from the phone come last, after the line, in the error colour.
    val danger = listOf("menu:RemoveFromAlbum", "menu:RemoveDeviceCopy")
    assertEquals(danger, shown.takeLast(2).map { it.first })
    assertTrue("the safe ones before: $shown", shown.dropLast(2).none { it.first in danger } && shown.size > 2)
    val line = compose.onNodeWithTag("viewer-menu-line").fetchSemanticsNode().boundsInRoot
    assertTrue(shown.dropLast(2).all { it.second < line.top } && shown.takeLast(2).all { it.second >= line.bottom })
    for (tag in danger) assertTrue(tag, compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrElse(Danger) { false })
    assertTrue(compose.onNodeWithTag("menu:SetAlbumCover").fetchSemanticsNode().config.getOrElse(Danger) { false }.not())
  }

  @Test
  fun `seen in a space, its owners and editors may make the photo its cover, and the app is told which space`() {
    val space = id("space")
    // Given an editor of the space.
    show(photo(1, owner = id("ann")), within = TimelineScope.Space(space), origin = ViewerOrigin.Other) {
      actions.places[TimelineScope.Space(space)] = ViewerPlace(space = de.opennoodle.gallery.core.api.ViewedSpace(mayCover = true))
    }
    // When they choose Set as space cover.
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:SetSpaceCover").performClick()
    compose.waitForIdle()
    // Then the app is asked to, within that space.
    assertEquals(listOf(ViewerAct.Menu(ViewerAction.SetSpaceCover) to TimelineScope.Space(space)), scene.actions.scoped)
  }

  @Test
  fun `a viewer of the space, or a server that does not say, gets no cover entry`() {
    val space = id("space")
    show(photo(1, owner = id("ann")), within = TimelineScope.Space(space), origin = ViewerOrigin.Other) {
      actions.places[TimelineScope.Space(space)] = ViewerPlace(space = de.opennoodle.gallery.core.api.ViewedSpace(mayCover = false))
    }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("menu:OpenInfo").assertIsDisplayed()
    compose.onAllNodesWithTag("menu:SetSpaceCover").assertCountEquals(0)
  }

  @Test
  fun `without the server a photo not on the phone says so, and what needs the server is disabled`() {
    show(photo(1), photo(2, device = true))
    compose.runOnIdle {
      scene.online.value = false
      scene.actions.online = false
      scene.pictures.inexact = true
    }
    // Pictures are read anew without the server.
    compose.waitForIdle()
    compose.onNodeWithText("Full size is not on this device").assertIsDisplayed()
    compose.onNodeWithTag("bar:Delete").assertIsNotEnabled()
    compose.onNodeWithTag("bar:Share").assertIsNotEnabled()
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    compose.onNodeWithText("Full size is not on this device").assertDoesNotExist()
    compose.onNodeWithTag("bar:Share").assertIsEnabled()
  }

  @Test
  fun `a locked photo is not shown outside the locked folder`() {
    show(photo(1, visibility = AssetVisibility.Locked))
    assertNull(scene.stage.opened)
  }

  @Test
  fun `in read-only mode there are no actions`() {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = androidx.compose.runtime.remember { Scene(scope).also { scene = it } }
        made.actions.readOnly = true
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.timelines.show(photo(1))
      scene.stage.open(TimelineScope.Main(), row(1))
    }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer-bar").assertDoesNotExist()
    compose.onNodeWithTag("viewer-favorite").assertDoesNotExist()
  }

  @Test
  fun `a stack shows its pictures, and a tap shows one of them`() {
    val stack = id("stack")
    show(photo(1, stack = stack)) { timelines.stacks[stack] = listOf(photo(1, stack = stack), photo(7, stack = stack)) }
    compose.onNodeWithTag("viewer-stack").assertIsDisplayed()
    compose.onAllNodesWithTag("viewer-stack-member")[1].performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("bar:Delete").performClick()
    compose.waitForIdle()
    assertEquals("acts on the picture shown", row(7), scene.actions.acts.single().second.ref.row)
  }

  /** A stack of 1, which is on top, and 7, between two other photos; 7 is chosen in the strip. */
  private fun showSeven(prepare: Scene.() -> Unit = {}) {
    val stack = id("stack")
    show(photo(3), photo(1, stack = stack, top = true), photo(4), open = 1) {
      timelines.photos[row(7)] = photo(7, stack = stack)
      timelines.stacks[stack] = listOf(photo(1, stack = stack, top = true), photo(7, stack = stack))
      prepare()
    }
    compose.onAllNodesWithTag("viewer-stack-member")[1].performClick()
    compose.waitForIdle()
  }

  /** What the server and the database have once 7 is on top. */
  private fun sevenIsOnTop() {
    val stack = id("stack")
    scene.timelines.photos[row(1)] = photo(1, stack = stack)
    scene.timelines.photos[row(7)] = photo(7, stack = stack, top = true)
    scene.timelines.stacks[stack] = listOf(photo(7, stack = stack, top = true), photo(1, stack = stack))
  }

  private fun putOnTop() {
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:PutOnTop").performClick()
    compose.waitForIdle()
  }

  private fun assertNotOffered() {
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("menu:Unstack").assertIsDisplayed()
    compose.onNodeWithTag("menu:PutOnTop").assertDoesNotExist()
  }

  @Test
  fun `the top of a stack is not offered to go on top`() {
    show(photo(1, stack = id("stack"), top = true))
    assertNotOffered()
  }

  @Test
  fun `a photo put on top of its stack stays open where the list has it now, and is not offered to go there again`() {
    showSeven { actions.outcome = ActOutcome.Told("On top now") }
    putOnTop()
    assertEquals(ViewerAct.Menu(ViewerAction.PutOnTop) to row(7), scene.actions.acts.single().let { it.first to it.second.ref.row })
    compose.onNodeWithText("On top now").assertIsDisplayed()
    fun reads() = scene.pictures.asked.count { it.first == row(7) && it.second != ImagePurpose.Cell }
    val before = reads()
    // When the list has 7 in the place of 1.
    compose.runOnIdle {
      sevenIsOnTop()
      scene.timelines.show(photo(3), scene.timelines.photos.getValue(row(7)), photo(4))
    }
    compose.waitForIdle()
    // Then 7 is the photo that is open, the grid under it knows, and the menu has nothing left to do for it.
    assertEquals(row(7), scene.stage.opened?.row)
    assertEquals(row(7), scene.places.hidden)
    compose.onAllNodesWithTag("viewer-stack-member").assertCountEquals(2)
    assertEquals("its picture stays, so nothing blinks", before, reads())
    assertNotOffered()
  }

  @Test
  fun `where the list stays as it is, a photo put on top is not offered to go there again`() {
    // Given favorites, say, which list every photo and not stacks.
    showSeven()
    compose.runOnIdle { sevenIsOnTop() }
    putOnTop()
    assertEquals(row(1), scene.stage.opened?.row)
    assertNotOffered()
  }

  @Test
  fun `a photo that could not be put on top says so and can be tried again`() {
    showSeven { actions.outcome = ActOutcome.Failed(de.opennoodle.gallery.core.model.AppError.Unreachable) }
    putOnTop()
    assertEquals(row(1), scene.stage.opened?.row)
    putOnTop()
    assertEquals(2, scene.actions.acts.size)
  }

  @Test
  fun `a member of a stack is drawn from its own pictures, never from the cover's`() {
    val stack = id("stack")
    show(photo(1, stack = stack)) {
      timelines.stacks[stack] = listOf(photo(1, stack = stack), photo(7, stack = stack), photo(8, stack = stack))
    }
    compose.onAllNodesWithTag("viewer-stack-member")[1].performClick()
    compose.waitForIdle()
    // Its own small picture first: the cover's that the viewer opened with is no stand-in for it.
    assertTrue(scene.pictures.asked.toString(), (row(7) to ImagePurpose.Whole) in scene.pictures.asked)
    compose.onAllNodesWithTag("viewer-stack-member")[2].performClick()
    compose.waitForIdle()
    // Another member, of the same version as the one before, is read for the page too, not only for the strip.
    assertTrue(scene.pictures.asked.toString(), scene.pictures.asked.any { it.first == row(8) && it.second != ImagePurpose.Cell })
  }

  @Test
  fun `dragging it down far enough closes it`() {
    show(photo(1), photo(2))
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeDown(startY = centerY, endY = centerY + 400f) }
    compose.waitForIdle()
    assertNull(scene.stage.opened)
  }

  @Test
  fun `the open photo is kept as ids, and comes back`() {
    show(photo(1), photo(2))
    val saved = compose.runOnIdle { scene.stage.opened!!.save() }
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    compose.runOnIdle { scene.stage.restore(OpenPhoto.restore(saved)) }
    compose.waitForIdle()
    compose.onNodeWithTag("viewer").assertIsDisplayed()
    assertEquals(RowKey(0, 1), scene.stage.opened?.row)
  }
}
