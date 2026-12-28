package de.opennoodle.gallery.feature.folders

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.FolderOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.folderTree
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `folder.page.dart`: what each state shows, and where a tap leads. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class FolderScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val tree = folderTree(listOf("/data/upload/a/16", "/data/upload/a/fb", "/data/upload/b", "/data/library"), FolderOrder.Ascending)
  private val pictures = StillPictures()
  private val timelines = FakeTimelines()
  private val opened = ArrayList<String>()
  private val crumbs = ArrayList<String>()
  private val photos = ArrayList<RemoteId>()
  private var orders = 0
  private var retries = 0
  private var backs = 0
  private var actions by mutableStateOf(FolderActions({ opened += it }, { crumbs += it }, { photos += it }))
  private var state by mutableStateOf(FolderState("", FolderOrder.Ascending))
  private var isSet = false

  private fun show(path: String, content: FolderContent? = null, photos: FolderPhotos = FolderPhotos.None, order: FolderOrder = FolderOrder.Ascending) {
    state = FolderState(path, order, content ?: FolderContent.Shown(tree.find(path)!!, null), photos)
    if (!isSet) compose.setContent { Window { FolderScreen(state, pictures, actions, { orders++ }, { retries++ }, { backs++ }) } }
    isSet = true
    compose.waitForIdle()
  }

  private fun shown(size: Int, notHere: Int = 0, staleSince: Long? = null): FolderPhotos.Shown {
    val source = timelines.open(TimelineScope.RemoteAssets(List(size) { id(it) }))
    return FolderPhotos.Shown(source, snapshot(size), notHere, staleSince)
  }

  @Test
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Window { FolderScreen(state, pictures, actions, { }, { }, { }) } } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
  }

  @Test
  fun `the folders at the top, with how many each holds, and a tap opens one`() {
    show("")
    compose.onNodeWithText("Folders").assertIsDisplayed()
    compose.onNodeWithTag("counts").assertTextContains("1 folder")
    compose.onNodeWithTag("folder:data").assertTextContains("2 folders").performClick()
    assertEquals(listOf("data"), opened)
    assertTrue("the top has no way back to itself", compose.onAllNodes(androidx.compose.ui.test.hasTestTag("crumbs")).fetchSemanticsNodes().isEmpty())
    compose.onNodeWithTag("back").performClick()
    assertEquals(1, backs)
  }

  @Test
  fun `a search leaves the folders that match, or says that nothing does`() {
    show("data/upload")
    state = FolderState("data/upload", FolderOrder.Ascending, state.content, typed = "b")
    compose.onNodeWithTag("folder:b").assertIsDisplayed()
    assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasTestTag("folder:a")).fetchSemanticsNodes().isEmpty())
    state = FolderState("data/upload", FolderOrder.Ascending, state.content, typed = "xyz")
    compose.onNodeWithTag("no-match").assertIsDisplayed()
  }

  @Test
  fun `the way down is shown, and each folder above leads back`() {
    show("data/upload/a")
    compose.onNode(hasText("a") and isHeading()).assertIsDisplayed()
    compose.onNodeWithTag("crumb:data/upload").performClick()
    compose.onNodeWithTag("crumb:").performClick()
    assertEquals(listOf("data/upload", ""), crumbs)
    val here = compose.onNodeWithTag("crumb:data/upload/a").fetchSemanticsNode()
    assertNull("where one is, is not offered", here.config.getOrNull(SemanticsActions.OnClick))
    compose.onNodeWithTag("folder:16").assertIsDisplayed()
  }

  @Test
  fun `the order is said and turned`() {
    show("")
    compose.onNodeWithTag("order").assertContentDescriptionContains("A to Z, oldest photos first", substring = true).performClick()
    assertEquals(1, orders)
    show("", order = FolderOrder.Descending)
    compose.onNodeWithTag("order").assertContentDescriptionContains("Z to A, newest photos first", substring = true)
  }

  @Test
  fun `offline, what was loaded last is shown and said to be so`() {
    show("data", FolderContent.Shown(tree.find("data")!!, NOW))
    compose.onNodeWithTag("stale").assertTextContains("Offline · as last loaded on", substring = true)
    compose.onNodeWithTag("folder:upload").assertIsDisplayed()
  }

  @Test
  fun `the photos' own age counts too`() {
    show("data/upload/b", photos = shown(4, staleSince = NOW))
    compose.onNodeWithTag("stale").assertIsDisplayed()
  }

  @Test
  fun `with nothing loaded and no server, the server is needed, and retry asks again`() {
    show("", FolderContent.Missing(AppError.Unreachable))
    compose.onNodeWithTag("needs-server").assertIsDisplayed()
    compose.onNodeWithText("Folders are known only to your server", substring = true).assertIsDisplayed()
    compose.onNodeWithTag("retry").performClick()
    assertEquals(1, retries)
  }

  @Test
  fun `a failure of another kind says the folder failed`() {
    show("", FolderContent.Missing(AppError.Bug(IllegalStateException())))
    compose.onNodeWithTag("failed").assertIsDisplayed()
    compose.onNodeWithText("Failed to load folder").assertIsDisplayed()
  }

  @Test
  fun `loading, gone and empty`() {
    show("", FolderContent.Loading)
    compose.onNodeWithTag("loading").assertIsDisplayed()
    show("x", FolderContent.Gone)
    compose.onNodeWithText("Folder not found").assertIsDisplayed()
    show("data/upload/b", photos = shown(0))
    compose.onNodeWithText("This folder is empty").assertIsDisplayed()
  }

  @Test
  fun `photos lie in the grid, counted, and a tap opens one`() {
    show("data/upload/b", photos = shown(30))
    compose.onNodeWithTag("counts").assertTextContains("30 photos")
    compose.onNodeWithTag("grid").performTouchInput { down(Offset(20f, 20f)); up() }
    compose.waitForIdle()
    assertEquals(1, photos.size)
    assertEquals("one grid's pictures", 1, pictures.made)
  }

  @Test
  fun `without a viewer a tap opens nothing, and nothing is ever selected`() {
    actions = FolderActions({ opened += it }, { crumbs += it }, null)
    show("data/upload/b", photos = shown(30))
    compose.onNodeWithTag("grid").performTouchInput { down(Offset(20f, 20f)); up() }
    compose.onNodeWithTag("grid").performTouchInput { longClick(Offset(20f, 20f)) }
    compose.waitForIdle()
    assertTrue(photos.isEmpty())
    compose.onNodeWithTag("counts").assertTextContains("30 photos")
  }

  @Test
  fun `the folders in a folder of photos ride above them`() {
    val both = folderTree(listOf("/p", "/p/q"), FolderOrder.Ascending)
    state = FolderState("p", FolderOrder.Ascending, FolderContent.Shown(both.find("p")!!, null), shown(6, notHere = 2))
    compose.setContent { Window { FolderScreen(state, pictures, actions, { }, { }, { }) } }
    compose.waitForIdle()
    compose.onNodeWithTag("folder:q").assertIsDisplayed().performClick()
    assertEquals(listOf("p/q"), opened)
    compose.onNodeWithTag("not-here").assertTextContains("2 photos of this folder are not on this device yet.")
    compose.onNodeWithTag("counts").assertTextContains("1 folder · 6 photos")
  }

  @Test
  fun `photos not on this phone are said where there is no grid, and their failure can be retried`() {
    show("data/upload/b", photos = shown(0, notHere = 3))
    compose.onNodeWithTag("not-here").assertTextContains("3 photos", substring = true)
    show("data/upload/b", photos = FolderPhotos.Missing(AppError.Offline))
    compose.onNodeWithTag("photos-missing").assertIsDisplayed()
    compose.onNodeWithTag("retry-photos").performClick()
    assertEquals(1, retries)
  }

  @Test
  fun `a screen reader hears each folder as one button with its name and count`() {
    show("data")
    val row = compose.onNodeWithTag("folder:upload", useUnmergedTree = false).fetchSemanticsNode()
    assertEquals(androidx.compose.ui.semantics.Role.Button, row.config.getOrNull(SemanticsProperties.Role))
    assertEquals(listOf("upload", "2 folders"), row.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
    compose.onNode(hasText("data") and isHeading()).assertIsDisplayed()
  }
}
