package de.opennoodle.gallery.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import de.opennoodle.gallery.core.model.RowKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Tab
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot
import de.opennoodle.gallery.ui.design.shell.LocalTitleSlot
import de.opennoodle.gallery.ui.design.shell.PageDock
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `favorite.page.dart`, `trash.page.dart`, `drift_favorite_page_test.dart`: a list of Library as a page of its own. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class ListPageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val timelines = FakeTimelines()
  private val pictures = pagePictures()

  private class Mutations : AssetMutationsPort {
    val asked = ArrayList<Mutation>()
    var answer = MutationResult(emptyList(), count = 7)
    override fun start(mutation: Mutation): Deferred<MutationResult> = CompletableDeferred(answer).also { asked += mutation }
    override suspend fun setProfilePicture(png: ByteArray): AppError? = null
  }

  private val mutations = Mutations()
  private var context by mutableStateOf(ListPageContext(isOnline = true, trashDays = 30, trash = TrashActions(mutations)))
  private var left = 0

  private val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job() + kotlinx.coroutines.Dispatchers.Unconfined)
  private val opened = ArrayList<RowKey>()
  private var barFor: de.opennoodle.gallery.core.api.Selection? = null

  private var dock: PageDock? = null
  private var root: TabHost? = null
  private var searched by mutableStateOf(false)
  private var isThere by mutableStateOf(true)

  private fun show(list: PhotoList, photos: Int?, selectable: Boolean = false) {
    if (photos != null) timelines.lists[list.scope] = TimelineState.Ready(snapshot(photos))
    if (selectable) context = ListPageContext(context.isOnline, context.trashDays, context.trash, open = { opened += it }, actions = { barFor = it })
    else context = ListPageContext(context.isOnline, context.trashDays, context.trash, open = { opened += it })
    val model = ListPageModel(timelines, list.scope, work)
    compose.setContent {
      Window {
        scheme = androidx.compose.material3.MaterialTheme.colorScheme
        CompositionLocalProvider(LocalPageDock provides dock, LocalTabRoot provides root, LocalTitleSlot provides if (searched) ({ Text("3 photos") }) else null) {
          if (isThere) ListPage(list, model, pictures, context, { left++ })
        }
      }
    }
    compose.waitForIdle()
  }

  @Test
  fun `favorites with none say how to get some`() {
    show(PhotoList.Favorites, 0)
    compose.onNodeWithTag("empty").assertIsDisplayed()
    compose.onNodeWithText("Add favorites to quickly find your best pictures and videos").assertExists()
    compose.onNodeWithTag("grouping").assertDoesNotExist()
  }

  @Test
  fun `photos come with their count and Years, Months and All`() {
    show(PhotoList.Videos, 1200)
    compose.onNodeWithText("Videos").assertExists()
    compose.onNodeWithText("1,200 items").assertExists()
    compose.onNodeWithTag("grouping").assertIsDisplayed()
    compose.onNodeWithText("Years").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("empty").assertDoesNotExist()
  }

  @Test
  fun `an index that cannot be read says so, and tries again`() {
    timelines.lists[TimelineScope.Archive] = TimelineState.Failed(IllegalStateException())
    show(PhotoList.Archive, null)
    compose.onNodeWithTag("failed").assertIsDisplayed()
    compose.onNodeWithTag("retry").performClick()
    assertEquals(1, timelines.opened.single().refreshed)
  }

  @Test
  fun `while it is read there is neither a note nor a count`() {
    show(PhotoList.RecentlyAdded, null)
    compose.onNodeWithTag("empty").assertDoesNotExist()
    compose.onNodeWithTag("failed").assertDoesNotExist()
    compose.onNodeWithText("items", substring = true).assertDoesNotExist()
  }

  @Test
  fun `back leaves`() {
    show(PhotoList.Favorites, 3)
    compose.onNodeWithTag("back").performClick()
    assertEquals(1, left)
  }

  // ---- the dock

  @Test
  fun `a list the server can search stands over the dock, which has its Years, Months and All`() {
    val over = PageDock().apply { tabs = 90.dp; row = 60.dp }
    dock = over
    show(PhotoList.Videos, 30, selectable = true)
    assertTrue(over.wanted)
    assertNotNull(over.grouping)
    compose.onNodeWithTag("grouping").assertDoesNotExist()
    hold()
    assertTrue("a selection's bar takes its place", over.selecting)
    compose.onNodeWithTag("stop-selecting").performClick()
    compose.waitForIdle()
    assertFalse(over.selecting)
    isThere = false
    compose.waitForIdle()
    assertFalse(over.wanted)
    assertNull(over.grouping)
  }

  @Test
  fun `searched, the title has the search's count and not the list's`() {
    dock = PageDock().apply { tabs = 90.dp }
    show(PhotoList.Favorites, 30)
    compose.onNodeWithText("30 items").assertExists()
    searched = true
    compose.waitForIdle()
    compose.onNodeWithText("3 photos").assertIsDisplayed()
    compose.onNodeWithText("30 items").assertDoesNotExist()
  }

  @Test
  fun `the trash, which nothing can search, has no dock and its own row`() {
    val over = PageDock().apply { tabs = 90.dp }
    dock = over
    show(PhotoList.Trash, 30)
    assertFalse(over.wanted)
    compose.onNodeWithTag("grouping").assertIsDisplayed()
  }

  @Test
  fun `where there is no dock, as on a phone lying down, it has its own row`() {
    dock = PageDock()
    show(PhotoList.Favorites, 30)
    compose.onNodeWithTag("grouping").assertIsDisplayed()
  }

  @Test
  fun `as a tab of the bar its Years, Months and All stand in the shell's dock`() {
    val tab = TabHost(Tab.Favorites, DockFold(1f)).apply { room = ShellRoom(84.dp, 160.dp) }
    root = tab
    show(PhotoList.Favorites, 30)
    assertNotNull(tab.grouping)
    compose.onNodeWithTag("grouping").assertDoesNotExist()
    isThere = false
    compose.waitForIdle()
    assertNull(tab.grouping)
  }

  // ---- the trash

  @Test
  fun `an empty trash says how long things stay in it`() {
    show(PhotoList.Trash, 0)
    compose.onNodeWithText("Trashed items will be permanently deleted after 30 days").assertExists()
    compose.onNodeWithTag("trash-menu").assertIsNotEnabled()
  }

  @Test
  fun `above the photos of the trash it says how long they stay, and nothing where the server has not said`() {
    show(PhotoList.Trash, 7)
    compose.onNodeWithTag("trash-info", useUnmergedTree = true).assertExists()
    context = ListPageContext(trashDays = null)
    compose.waitForIdle()
    compose.onNodeWithTag("trash-info", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun `emptying asks first, the server does it, and says how many`() {
    show(PhotoList.Trash, 7)
    compose.onNodeWithTag("trash-menu").performClick()
    compose.onNodeWithTag("empty-trash").performClick()
    assertEquals(emptyList<Mutation>(), mutations.asked)
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(listOf<Mutation>(Mutation.EmptyTrash), mutations.asked)
    compose.onNodeWithText("Permanently deleted 7 assets").assertExists()
  }

  @Test
  fun `emptying is red and last in the menu, and asks in red`() {
    show(PhotoList.Trash, 7)
    compose.onNodeWithTag("trash-menu").performClick()
    val restore = compose.onNodeWithTag("restore-all").fetchSemanticsNode().boundsInRoot
    val empty = compose.onNodeWithTag("empty-trash").fetchSemanticsNode().boundsInRoot
    assertTrue("$restore above $empty", restore.bottom <= empty.top)
    val error = scheme.error
    assertEquals(error, ink(hasText("Empty trash") and hasAnyAncestor(hasTestTag("empty-trash"))))
    compose.onNodeWithTag("empty-trash").performClick()
    assertEquals(error, ink(hasAnyAncestor(hasTestTag("confirm")) and hasText("Empty trash")))
    assertNotEquals(error, ink(hasAnyAncestor(hasTestTag("other")) and hasText("Cancel")))
  }

  private lateinit var scheme: androidx.compose.material3.ColorScheme

  /** The colour a text is drawn in. */
  private fun ink(matcher: androidx.compose.ui.test.SemanticsMatcher): androidx.compose.ui.graphics.Color {
    val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
    compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(results)
    return results.single().layoutInput.style.color
  }

  @Test
  fun `restoring all can be called off, and what failed says so`() {
    mutations.answer = MutationResult(emptyList(), error = AppError.Unreachable)
    show(PhotoList.Trash, 7)
    compose.onNodeWithTag("trash-menu").performClick()
    compose.onNodeWithTag("restore-all").performClick()
    compose.onNodeWithTag("other").performClick()
    assertTrue(mutations.asked.isEmpty())
    compose.onNodeWithTag("trash-menu").performClick()
    compose.onNodeWithTag("restore-all").performClick()
    compose.onNodeWithTag("confirm").performClick()
    compose.waitForIdle()
    assertEquals(listOf<Mutation>(Mutation.RestoreTrash), mutations.asked)
    compose.onNodeWithText("Error occurred").assertExists()
  }

  @Test
  fun `offline the trash's actions are there, disabled, and say why`() {
    context = ListPageContext(isOnline = false, trashDays = 30, trash = TrashActions(mutations))
    show(PhotoList.Trash, 7)
    compose.onNodeWithTag("trash-menu").assertIsEnabled().performClick()
    compose.onNodeWithTag("empty-trash").assertIsNotEnabled()
    compose.onNodeWithTag("restore-all").assertIsNotEnabled()
    compose.onNodeWithTag("empty-trash").assert(hasText("Offline", substring = true))
  }

  @Test
  fun `in read-only mode the trash has no actions`() {
    context = ListPageContext(isOnline = true, trashDays = 30, trash = null)
    show(PhotoList.Trash, 7)
    compose.onNodeWithTag("trash-menu").assertDoesNotExist()
  }


  // ---- photos and selecting

  private fun hold() {
    compose.onNodeWithTag("grid").performTouchInput { down(androidx.compose.ui.geometry.Offset(50f, 250f)) }
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(700, java.util.concurrent.TimeUnit.MILLISECONDS)
    compose.onNodeWithTag("grid").performTouchInput { up() }
    compose.waitForIdle()
  }

  @Test
  fun `a tap opens the photo`() {
    show(PhotoList.Favorites, 30)
    compose.onNodeWithTag("grid").performTouchInput { down(androidx.compose.ui.geometry.Offset(50f, 250f)); up() }
    compose.waitForIdle()
    assertEquals(1, opened.size)
  }

  @Test
  fun `holding selects, the header says how many, the bar comes and back ends it`() {
    show(PhotoList.Trash, 30, selectable = true)
    hold()
    compose.onNodeWithText("1 selected").assertExists()
    compose.onNodeWithTag("grouping").assertDoesNotExist()
    assertEquals(1, barFor?.state?.value?.size)
    compose.onNodeWithTag("stop-selecting").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("1 selected").assertDoesNotExist()
  }

  @Test
  fun `without a bar, as in read-only mode, nothing is selected`() {
    show(PhotoList.Favorites, 30)
    hold()
    compose.onNodeWithText("1 selected").assertDoesNotExist()
  }
}
