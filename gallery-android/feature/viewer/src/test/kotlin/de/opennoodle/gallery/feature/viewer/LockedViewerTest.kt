package de.opennoodle.gallery.feature.viewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CastPhase
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.api.CastState
import de.opennoodle.gallery.core.api.Mutation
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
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
    // The description is a field to write in, where a long press selects: the tests below are about what is selected.
    val copies = SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick) and hasTestTag("details-description").not()
    showDetails(secret(1))
    compose.onAllNodes(copies, useUnmergedTree = true).assertCountEquals(0)
    compose.runOnIdle { detailsOf = photo(1) }
    compose.waitForIdle()
    assertTrue(compose.onAllNodes(copies, useUnmergedTree = true).fetchSemanticsNodes().size > 3)
  }

  private val clipboard get() = compose.activity.getSystemService(ClipboardManager::class.java)

  private fun select(field: String) {
    compose.onNodeWithTag(field).performTextInputSelection(TextRange(0, 6))
    compose.waitForIdle()
  }

  private fun describe(photo: AssetDetails) {
    details.info.value = info(exif(description = "secret words"))
    showDetails(photo)
    compose.onNodeWithTag("details-description").performScrollTo().performClick()
    select("details-description")
  }

  /** In the sheet, which is a window of its own. */
  private fun typeTag(photo: AssetDetails) {
    showDetails(photo)
    compose.onNodeWithTag("details-add-tag").performScrollTo().performClick()
    compose.onNodeWithTag("tag-search").performTextReplacement("secret words")
    select("tag-search")
  }

  private fun copied(field: String, how: SemanticsPropertyKey<AccessibilityAction<() -> Boolean>>): String? {
    compose.onNodeWithTag(field).performSemanticsAction(how)
    compose.waitForIdle()
    return clipboard.primaryClip?.getItemAt(0)?.text?.toString()
  }

  @Test
  fun `words selected in the description of a locked photo reach no other app`() {
    describe(secret(1))
    assertNull(copied("details-description", SemanticsActions.CopyText))
    select("details-description")
    assertNull(copied("details-description", SemanticsActions.CutText))
    compose.onNodeWithTag("details-description").assertTextEquals(" words")
    // What a keyboard cuts can still be put back here: writing it is not in the way.
    compose.onNodeWithTag("details-description").performSemanticsAction(SemanticsActions.PasteText)
    compose.waitForIdle()
    compose.onNodeWithTag("details-description").assertTextEquals("secret words")
  }

  @Test
  fun `nor do words typed to find or make a tag for it`() {
    typeTag(secret(1))
    assertNull(copied("tag-search", SemanticsActions.CopyText))
    select("tag-search")
    assertNull(copied("tag-search", SemanticsActions.CutText))
  }

  /** The calendar has a field too, for who types a date. */
  @Test
  fun `nor does its date`() {
    showDetails(secret(1))
    compose.onNodeWithTag("details-edit-date").performClick()
    compose.onNodeWithTag("date-time-field").performClick()
    compose.onNodeWithContentDescription("text input", substring = true).performClick()
    val date = hasSetTextAction() and hasTestTag("details-description").not()
    compose.onNode(date).performTextInputSelection(TextRange(0, 4))
    compose.onNode(date).performSemanticsAction(SemanticsActions.CopyText)
    compose.waitForIdle()
    assertNull(clipboard.primaryClip)
  }

  @Test
  fun `words selected at any other photo are copied`() {
    describe(photo(1))
    assertEquals("secret", copied("details-description", SemanticsActions.CopyText))
  }

  @Test
  fun `and so are those of its tags`() {
    typeTag(photo(1))
    assertEquals("secret", copied("tag-search", SemanticsActions.CopyText))
  }

  /** What the menu over the selection [open] made has, by the names the system or the other app gives it. */
  private fun menu(open: () -> Unit): List<Any> {
    // An app that takes text, as a translator or a messenger does.
    @Suppress("DEPRECATION")
    shadowOf(compose.activity.packageManager).addResolveInfoForIntent(
      Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"),
      ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
          packageName = "other.app"
          name = "other.app.Translate"
          exported = true
          applicationInfo = ApplicationInfo().apply { packageName = "other.app" }
        }
        nonLocalizedLabel = "Translate"
      },
    )
    clipboard.setPrimaryClip(ClipData.newPlainText("", "to paste"))
    open()
    // It is asked for beside the frames.
    compose.waitUntil { menus.isNotEmpty() }
    return menus.last().data().components.map { it.key }
  }

  private val menus = ArrayList<TextContextMenuDataProvider>()
  private val menuOfTest = object : TextContextMenuProvider {
    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
      menus += dataProvider
      awaitCancellation()
    }
  }

  private fun describeWithMenu(photo: AssetDetails) {
    details.info.value = info(exif(description = "secret words"))
    detailsOf = photo
    compose.setContent {
      Window {
        CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menuOfTest) {
          Column(Modifier.verticalScroll(rememberScrollState())) { PhotoDetails(detailsOf, details) }
        }
      }
    }
    compose.onNodeWithTag("details-description").performScrollTo().performClick()
    select("details-description")
    // The way of a screen reader to the menu that a long press opens.
    compose.onNodeWithTag("details-description").performSemanticsAction(SemanticsActions.OnLongClick)
  }

  /** Share, Web search and Translate are other apps, and what the phone recognizes in the words leads to more of them. */
  @Test
  fun `the menu over selected words of a locked photo has no other app in it`() {
    assertEquals(listOf(TextContextMenuKeys.PasteKey, TextContextMenuKeys.SelectAllKey), menu { describeWithMenu(secret(1)) })
  }

  @Test
  fun `the menu of any other photo keeps all it has`() {
    val there = menu { describeWithMenu(photo(1)) }
    assertTrue("$there", there.containsAll(listOf(TextContextMenuKeys.CutKey, TextContextMenuKeys.CopyKey, TextContextMenuKeys.PasteKey)))
    assertTrue("$there", there.any { it !in listOf(TextContextMenuKeys.CutKey, TextContextMenuKeys.CopyKey, TextContextMenuKeys.PasteKey, TextContextMenuKeys.SelectAllKey) })
  }

  /** What the keyboard of the focused field is told. */
  private fun keyboard(): Int {
    val info = EditorInfo()
    compose.runOnIdle {
      val views = WindowInspector.getGlobalWindowViews().mapNotNull { it.findFocus() }
      assertNotNull("a keyboard is connected", views.firstNotNullOfOrNull { it.onCreateInputConnection(info) })
    }
    return info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
  }

  @Test
  fun `the keyboard is asked not to learn the words of a locked photo`() {
    describe(secret(1))
    assertEquals(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, keyboard())
  }

  @Test
  fun `nor those of its tags`() {
    typeTag(secret(1))
    assertEquals(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, keyboard())
  }

  @Test
  fun `the keyboard is told nothing about any other photo`() {
    describe(photo(1))
    assertEquals(0, keyboard())
  }

  /** What the system keeps of the app while it is away, on its disk too. */
  private fun kept(): String {
    val state = Bundle()
    compose.runOnIdle { InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(compose.activity, state) }
    return written(state)
  }

  private fun written(value: Any?): String = when (value) {
    is Bundle -> value.keySet().joinToString { @Suppress("DEPRECATION") written(value.get(it)) }
    is Iterable<*> -> value.joinToString { written(it) }
    is Map<*, *> -> value.values.joinToString { written(it) }
    is MutableState<*> -> written(value.value)
    else -> "$value"
  }

  /** A description not left yet, and in the sheet a tag to make and a search. */
  private fun draftAll() {
    compose.onNodeWithTag("details-add-tag").performScrollTo().performClick()
    compose.onNodeWithTag("details-description").performTextReplacement("a draft")
    compose.onNodeWithTag("tag-search").performTextReplacement("a new tag")
    compose.onNodeWithTag("tag-create").performClick()
    compose.onNodeWithTag("tag-search").performTextReplacement("a search")
    compose.waitForIdle()
  }

  @Test
  fun `what is being written about a locked photo is in no saved state`() {
    details.info.value = info()
    showDetails(secret(1))
    draftAll()
    val kept = kept()
    for (draft in listOf("a draft", "a new tag", "a search")) assertFalse(kept, draft in kept)
  }

  @Test
  fun `what is being written about any other photo is kept, and there again after a turn`() {
    val restoration = StateRestorationTester(compose)
    details.info.value = info()
    detailsOf = photo(1)
    restoration.setContent { Window { Column(Modifier.verticalScroll(rememberScrollState())) { PhotoDetails(detailsOf, details) } } }
    draftAll()
    restoration.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("tag-search").assertTextContains("a search")
    compose.onNodeWithTag("tag-made").assertExists()
    compose.onNodeWithTag("tag-cancel").performClick()
    compose.onNodeWithTag("details-description").assertTextEquals("a draft")
  }

  @Test
  fun `the saved state of any other photo does have it`() {
    details.info.value = info()
    showDetails(photo(1))
    draftAll()
    val kept = kept()
    for (draft in listOf("a draft", "a new tag", "a search")) assertTrue(kept, draft in kept)
  }

  @Test
  fun `a description is written and saved for a locked photo as for any other`() {
    details.info.value = info()
    showDetails(secret(1))
    compose.onNodeWithTag("details-description").performTextReplacement("By the lake")
    compose.onNodeWithTag("details-description").performImeAction()
    compose.waitForIdle()
    assertEquals(listOf(Mutation.SetDescription(secret(1).ref.remote!!, "By the lake")), details.changes)
  }

  /** Its button is not there: a finger that rests on it does nothing either. */
  @Test
  fun `a long press plays no locked motion photo, and any other`() {
    fun hold() {
      compose.onNodeWithTag("viewer-pages").performTouchInput {
        down(center)
        advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
        move()
      }
      compose.waitForIdle()
    }
    window(secret(1, motion = true)) { stage.open(TimelineScope.Locked, row(1)) }
    hold()
    assertEquals(0, clips.made.size)
    compose.onNodeWithTag("viewer-pages").performTouchInput { up() }
    compose.runOnIdle {
      scene.stage.close()
      scene.timelines.show(photo(1, motion = true))
      scene.stage.open(TimelineScope.Main(), row(1))
    }
    compose.waitForIdle()
    hold()
    assertEquals(1, clips.made.size)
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

  /** Taking a video away takes the player a while, in which it would sound on. */
  @Test
  fun `the folder closing silences its video before it goes, and its slideshow's`() {
    compose.mainClock.autoAdvance = false
    window(secret(1, AssetKind.Video), secret(2)) { stage.open(TimelineScope.Locked, row(1)) }
    repeat(60) { compose.mainClock.advanceTimeByFrame() }
    compose.runOnUiThread { scene.stage.play(TimelineScope.Locked, row(1)) }
    repeat(60) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(2, clips.made.size)
    compose.runOnUiThread { clips.made.forEach { it.play(true) } }
    compose.runOnUiThread { scene.locked.value = false }
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(listOf("pause", "pause"), clips.made.map { it.asked.last() })
    assertEquals(listOf(1, 1), clips.made.map { it.released })
  }

  @Test
  fun `also one that goes on in a turned window`() {
    val given = FakeClip().apply { play(true) }
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember {
          val kept = KeptClip(scope).apply { put(KeptClip.Kept(given, secret(1, AssetKind.Video).ref, original = false, muted = false, waits = false)) }
          Scene(scope, casting, clips, kept = kept).also {
            scene = it
            it.locked.value = true
          }
        }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.timelines.show(secret(1, AssetKind.Video))
      scene.stage.open(TimelineScope.Locked, row(1))
    }
    compose.waitForIdle()
    assertTrue(given.playing)
    assertEquals("it is the one that was given", 0, clips.made.size)
    close()
    assertEquals("pause", given.asked.last())
  }

  @Test
  fun `a video of another photo is left alone`() {
    show(secret(1))
    val other = FakeClip().apply { play(true) }
    compose.runOnIdle { scene.stage.clip(photo(2, kind = AssetKind.Video), false, other) }
    close()
    assertTrue(other.playing)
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
