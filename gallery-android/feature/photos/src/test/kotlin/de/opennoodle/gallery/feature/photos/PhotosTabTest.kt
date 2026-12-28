package de.opennoodle.gallery.feature.photos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageBudgets
import de.opennoodle.gallery.core.image.Pages
import de.opennoodle.gallery.core.image.Squares
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabTap
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.design.shell.DisplayOptionsButton
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.timeline.TimelineView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableSharedFlow
import de.opennoodle.gallery.ui.timeline.PhotoPlaces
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
import java.util.concurrent.TimeUnit

/** The Photos tab in the place the shell gives it. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PhotosTabTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val view: TimelineView get() {
    fun find(view: View): TimelineView? = view as? TimelineView ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
    return find(compose.activity.window.decorView)!!
  }

  /** Nothing is drawn here by itself. */
  private fun frames(count: Int = 60) {
    val canvas = Canvas(Bitmap.createBitmap(500, 1000, Bitmap.Config.ARGB_8888))
    repeat(count) {
      compose.runOnUiThread {
        view.computeScroll()
        view.draw(canvas)
      }
      shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
    }
    compose.waitForIdle()
  }

  private val settings = object : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }
  private val timelines = FakeTimelines()
  private val status = MutableStateFlow<SyncStatus?>(SyncStatus(completedAt = 1))
  private val link = MutableStateFlow<ServerLink?>(ServerLink("x", ServerState.Reachable))
  private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
  private val model = PhotosModel(scope, timelines, settings, status, link)
  private val squares = Squares(BitmapGraphics)
  private fun tiles(onReady: () -> Unit) =
    Tiles(scope, BitmapGraphics, { emptyList() }, { _, _, _ -> awaitCancellation() }, BitmapGraphics::hash, squares, Dispatchers.Unconfined, { 0 }, 1, onReady = onReady)
  private val pictures = PhotosPictures(
    GridPictures(
      { Pages(scope, BitmapGraphics, { emptyList() }, { _, _, _ -> awaitCancellation() }, squares, Dispatchers.Unconfined, { 0 }, 1, onReady = it) }, ::tiles, ImageBudgets.of(8L shl 30, false),
    ),
    OverviewTiles(make = ::tiles), OverviewTiles(make = ::tiles),
  )
  private val dock = DockFold(1f)
  private val host = TabHost(Tab.Photos, dock).apply {
    room = ShellRoom(96.dp, 120.dp)
    isShown = true
    policy = Policy()
  }
  private val back = BackOrder()
  private val opened = ArrayList<RowKey>()
  private var hooks by mutableStateOf(PhotosHooks(open = { row, _ -> opened += row }))

  @Composable
  private fun Stage(size: DpSize, dark: Boolean, fontScale: Float, language: String) {
    DeviceConfigurationOverride(
      DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
        DeviceConfigurationOverride.Locales(LocaleList(language)) then
        DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
    ) {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalHaptics provides Haptics(null), LocalBackOrder provides back) {
          GalleryTheme {
            Box(Modifier.testTag("window").background(MaterialTheme.colorScheme.surface)) {
              PhotosTab(host, model, pictures, hooks = hooks)
              Row(Modifier.testTag("actions")) {
                host.actions?.invoke(this)
                host.display?.let { DisplayOptionsButton(it) }
              }
            }
          }
        }
      }
    }
  }

  private fun show(photos: Int? = 3000, size: DpSize = DpSize(412.dp, 915.dp), dark: Boolean = false, fontScale: Float = 1f, language: String = "en") {
    compose.setContent { Stage(size, dark, fontScale, language) }
    compose.waitForIdle()
    if (photos != null) put(photos)
  }

  private fun put(photos: Int) {
    compose.runOnIdle { timelines.opened.last().state.value = TimelineState.Ready(list(photos)) }
    compose.waitForIdle()
  }

  private fun list(size: Int) = IndexSnapshot(
    1, size, null, LongArray(size) { size - it.toLong() }, IntArray(size) { 20_000 - it / 7 }, IntArray(size) { 0xFF445566.toInt() }, IntArray(size) { 32 },
    IntArray((size + 6) / 7) { it * 7 },
  )

  // ---- photos

  @Test fun `a tap opens the photo`() {
    show()
    compose.onNodeWithTag("grid").performTouchInput { down(Offset(50f, 150f)); up() }
    compose.waitForIdle()
    assertEquals(listOf(RowKey(0, 3000)), opened)
  }

  @Test fun `the header says the time on screen, and nothing while there are no photos`() {
    show(null)
    assertNull(host.title)
    put(3000)
    frames(5)
    compose.waitUntil(5_000) { host.title != null }
    assertTrue(host.title!!.text, host.title!!.text.contains("Oct"))
    assertEquals("2024", host.title!!.line)
    put(0)
    assertNull(host.title)
  }

  @Test fun `scrolling folds the dock, and the tab's own tap brings the top back`() {
    show()
    compose.onNodeWithTag("grid").performTouchInput { swipe(Offset(200f, 700f), Offset(200f, 200f), 300) }
    compose.waitForIdle()
    assertTrue(dock.folded)
    compose.runOnIdle { host.tap(TabTap(again = true)) }
    compose.waitForIdle()
    frames()
    assertFalse(dock.folded)
  }

  @Test fun `a photo that is asked for from elsewhere is shown, as All, and where it is can be asked`() {
    val asked = MutableSharedFlow<RowKey>(extraBufferCapacity = 1)
    var places: () -> PhotoPlaces? = { null }
    hooks = PhotosHooks(show = asked, places = { places = it })
    show()
    compose.runOnIdle { host.grouping!!.choose(Grouping.Years) }
    compose.waitForIdle()
    compose.runOnIdle { asked.tryEmit(RowKey(0, 1000)) }
    compose.waitForIdle()
    frames(5)
    assertEquals(Grouping.All, host.grouping!!.current)
    assertNotNull(compose.runOnIdle { places()!!.rectOf(RowKey(0, 1000)) })
    assertNull("one that is not here", compose.runOnIdle { asked.tryEmit(RowKey(0, 99_999)); places()!!.rectOf(RowKey(0, 99_999)) })
  }

  // ---- selecting

  private fun hold() {
    compose.onNodeWithTag("grid").performTouchInput { down(Offset(50f, 150f)) }
    shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
    compose.onNodeWithTag("grid").performTouchInput { up() }
    compose.waitForIdle()
  }

  @Test fun `holding selects, hides the dock and says how many`() {
    show()
    hold()
    assertTrue(host.selecting)
    assertEquals("1 selected", host.title?.text)
    assertEquals(BackLayer.Selection, back.next)
    compose.onNodeWithTag("stop-selecting").performClick()
    compose.waitForIdle()
    assertFalse(host.selecting)
    assertNull(back.next)
  }

  @Test fun `the memories stay while photos are selected, so holding one of the first row selects it alone`() {
    hooks = PhotosHooks(lane = { Box(Modifier.fillMaxWidth().height(160.dp).testTag("lane")) })
    show()
    frames(5)
    compose.onNodeWithTag("grid").performTouchInput { down(Offset(50f, 300f)) }
    shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
    compose.waitForIdle()
    assertEquals("1 selected", host.title?.text)
    compose.onNodeWithTag("lane").assertExists()
    // A finger never rests quite still.
    compose.onNodeWithTag("grid").performTouchInput { moveBy(Offset(0f, 4f)); up() }
    compose.waitForIdle()
    assertEquals("1 selected", host.title?.text)
  }

  @Test fun `back ends the selection`() {
    show()
    hold()
    compose.runOnIdle { runBlocking { back.go(emptyFlow()) } }
    compose.waitForIdle()
    assertFalse(host.selecting)
  }

  @Test fun `read-only ends it, and nothing can be selected`() {
    show()
    hold()
    host.policy = Policy(readOnly = true)
    compose.waitForIdle()
    assertFalse(host.selecting)
    hold()
    assertFalse(host.selecting)
  }

  // ---- Years and Months

  @Test fun `Years, Months and All are one list, and what is covered asks for nothing`() {
    show()
    val all = host.title
    assertFalse(view.hold)
    compose.runOnIdle { host.grouping!!.choose(Grouping.Years) }
    compose.waitForIdle()
    assertTrue(view.hold)
    assertEquals("Years", host.title!!.text)
    compose.onNodeWithTag("display-options").performClick()
    compose.onNodeWithTag("display:Smaller photos").assertDoesNotExist()
    compose.runOnIdle { host.grouping!!.choose(Grouping.All) }
    compose.waitForIdle()
    assertFalse(view.hold)
    assertEquals(all, host.title)
    assertEquals("looking moved nothing", 0.0, view.model.scroll, 0.0)
  }

  @Test fun `Months open where All is`() {
    show()
    compose.runOnIdle { view.jumpTo(2900) }
    compose.runOnIdle { host.grouping!!.choose(Grouping.Months) }
    compose.waitForIdle()
    assertEquals("2023", host.title!!.text)
  }

  @Test fun `selecting says so also when it was begun before Years were opened`() {
    show()
    compose.runOnIdle { model.selection.value!!.set(view.model.snapshot!!, 0..1, true) }
    compose.runOnIdle { host.grouping!!.choose(Grouping.Years) }
    compose.waitForIdle()
    assertEquals("2 selected", host.title!!.text)
  }

  // ---- display options

  private fun options() {
    compose.onNodeWithTag("display-options").performClick()
    compose.waitForIdle()
  }

  @Test fun `the library view is offered once a space is on the timeline, and chooses the list`() {
    show()
    options()
    compose.onNodeWithTag("display:Personal").assertDoesNotExist()
    compose.runOnIdle { timelines.hasTimelineSpace.value = true }
    compose.waitForIdle()
    compose.onNodeWithTag("display:Personal").performClick()
    compose.waitForIdle()
    assertEquals(LibraryView.Personal, settings.state.value.photoGrid.libraryView)
    assertEquals(2, timelines.opened.size)
  }

  @Test fun `zooming has a place without gestures, and what was chosen is remembered`() {
    show()
    options()
    repeat(2) {
      compose.onNodeWithTag("display:Smaller photos").performClick()
      compose.waitForIdle()
      frames()
    }
    assertEquals(4, settings.state.value.photoGrid.density)
  }

  @Test fun `at the last level there is nothing smaller`() {
    settings.state.value = AppSettings(photoGrid = PhotoGridSettings(density = Levels.last))
    show()
    options()
    compose.onNodeWithTag("display:Smaller photos").assertIsNotEnabled()
  }

  @Test fun `day headings are a choice`() {
    show()
    options()
    compose.onNodeWithTag("display:Day headings").performClick()
    assertTrue(settings.state.value.photoGrid.dayHeadings)
  }

  @Test fun `tiles per row is where the grid is again, also while it is open`() {
    show()
    compose.runOnIdle { settings.change { it.copy(photoGrid = it.photoGrid.withTilesPerRow(6)) } }
    compose.waitForIdle()
    options()
    compose.runOnIdle { settings.change { it.copy(photoGrid = it.photoGrid.withTilesPerRow(2)) } }
    compose.waitForIdle()
    compose.onNodeWithTag("display:Larger photos").assertIsNotEnabled()
  }

  // ---- the top

  @Test fun `at the very top the mark stands for the dates, and scrolled the dates come with photos under them`() {
    show()
    frames(5)
    compose.waitUntil(5_000) { host.title != null }
    assertTrue("the mark at the top", host.markStands)
    assertFalse(host.overPhotos)
    compose.onNodeWithTag("grid").performTouchInput { swipe(Offset(200f, 700f), Offset(200f, 200f), 300) }
    compose.waitForIdle()
    assertFalse("the dates once scrolled", host.markStands)
    assertTrue("photos under the title", host.overPhotos)
    // Back at the top, as the tab tapped again brings it.
    compose.runOnIdle { host.tap(TabTap(again = true)) }
    compose.waitForIdle()
    frames()
    assertTrue(host.markStands)
    assertFalse(host.overPhotos)
  }

  @Test fun `Years and a selection have their own title, and no photos under it`() {
    show()
    frames(5)
    compose.runOnIdle { host.grouping!!.choose(Grouping.Years) }
    compose.waitForIdle()
    assertFalse(host.markStands)
    assertFalse(host.overPhotos)
    compose.runOnIdle { host.grouping!!.choose(Grouping.All) }
    compose.waitForIdle()
    hold()
    assertFalse("selected", host.markStands)
  }

  @Test fun `tapped again away from All it goes to All`() {
    show()
    compose.runOnIdle { host.grouping!!.choose(Grouping.Months) }
    compose.waitForIdle()
    compose.runOnIdle { host.tap(TabTap(again = true)) }
    compose.waitForIdle()
    assertEquals(Grouping.All, host.grouping!!.current)
  }

  @Test fun `far out the title says no date, nearer it does`() {
    settings.state.value = AppSettings(photoGrid = PhotoGridSettings(density = 4))
    show()
    frames(5)
    compose.waitUntil(5_000) { host.title != null }
    assertEquals("", host.title!!.text)
    assertNull(host.title!!.line)
  }

  @Test fun `memories can be hidden from the display options, and are shown by default`() {
    var lane = false
    hooks = PhotosHooks(lane = {
      DisposableEffect(Unit) {
        lane = true
        onDispose { lane = false }
      }
    })
    show()
    frames(5)
    assertTrue("shown by default", lane)
    options()
    compose.onNodeWithTag("display:Show memories").performClick()
    compose.waitForIdle()
    assertFalse(settings.state.value.photoGrid.memoryLane)
    assertFalse("hidden", lane)
  }

  // ---- no photos

  private fun picture(name: String) {
    compose.waitForIdle()
    @OptIn(ExperimentalRoborazziApi::class)
    compose.onNode(hasTestTag("window")).captureRoboImage(
      "src/test/pictures/$name.png",
      RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))),
    )
  }

  @Test fun `nothing here`() {
    var asked = 0
    hooks = PhotosHooks(setUpBackup = { asked++ })
    show(0)
    compose.onNodeWithTag("empty:nothing-here").assertIsDisplayed()
    compose.onNodeWithTag("empty:action").performClick()
    assertEquals(1, asked)
    picture("empty-nothing-here")
  }

  @Test fun `on their way`() {
    status.value = SyncStatus(isRunning = true, received = 1234)
    show(0)
    compose.onNodeWithText("1,234 entries received so far.").assertIsDisplayed()
    picture("empty-arriving")
  }

  @Test fun unreachable() {
    status.value = SyncStatus()
    link.value = ServerLink("x", ServerState.Unreachable)
    show(0, dark = true)
    compose.onNodeWithTag("empty:unreachable").assertIsDisplayed()
    picture("empty-unreachable-dark")
  }

  @Test fun `nothing in this view`() {
    timelines.hasTimelineSpace.value = true
    settings.state.value = AppSettings(photoGrid = PhotoGridSettings(libraryView = LibraryView.Spaces))
    show(0, language = "ar")
    compose.onNodeWithTag("empty:nothing-in-view").assertIsDisplayed()
    picture("empty-view-rtl")
    compose.onNodeWithTag("empty:action").performClick()
    compose.waitForIdle()
    assertEquals(LibraryView.Both, settings.state.value.photoGrid.libraryView)
  }

  @Test fun `cannot be read`() {
    show(null)
    compose.runOnIdle { timelines.opened.last().state.value = TimelineState.Failed(IllegalStateException()) }
    compose.waitForIdle()
    compose.onNodeWithTag("empty:failed").assertIsDisplayed()
    picture("empty-failed")
    compose.onNodeWithTag("empty:action").performClick()
    assertEquals(1, timelines.opened.last().refreshes)
  }

  @Test fun `nothing here, largest font, lying`() {
    hooks = PhotosHooks(setUpBackup = {})
    show(0, DpSize(915.dp, 412.dp), fontScale = 2f, language = "de")
    picture("empty-lying-font-200")
  }

  @Test fun loading() {
    show(null)
    picture("loading")
  }

  @Test fun `photos that come later take the message's place`() {
    show(0)
    compose.onNodeWithTag("empty:nothing-here").assertIsDisplayed()
    put(40)
    compose.onNodeWithTag("empty:nothing-here").assertDoesNotExist()
    assertNotNull(compose.onNodeWithTag("grid").fetchSemanticsNode())
  }
}
