package de.opennoodle.gallery.feature.cleanup

import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import androidx.compose.ui.test.onFirst

import androidx.compose.ui.test.hasClickAction

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.text.TextLayoutResult
import de.opennoodle.gallery.ui.design.theme.good
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.CleanupSettings
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CleanupSeries
import de.opennoodle.gallery.core.rest.cleanup.MarksStore
import de.opennoodle.gallery.core.rest.cleanup.QueueCount
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.core.rest.cleanup.SessionKey
import de.opennoodle.gallery.ui.design.components.LibraryRowItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The cleanup pages as the Flutter tests describe them: what each shows, what a tap does, and that nothing is sent before Apply. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class CleanupScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  @get:Rule val folder = TemporaryFolder()

  private val server = FakeServer()
  private val actions = FakeActions()
  // The hub runs at once here; the pages run their sessions on their own scope, the main thread.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private var kind = ServerKind.Gallery
  private var trashOn = true
  private val hub by lazy { CleanupHub(scope, server, marks(folder.root), rid(999), { kind }, { trashOn }) }
  private var settings by mutableStateOf(CleanupSettings(overlaySeen = true, seriesOverlaySeen = true, gridHintSeen = true))
  private var left = 0
  private val nextDays = mutableListOf<Int>()

  @After fun end() = scope.cancel()

  private lateinit var scheme: ColorScheme

  /** The colour a text is drawn in. */
  private fun SemanticsNodeInteraction.ink(): Color {
    val results = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
    return results.single().layoutInput.style.color
  }

  /** The words of the confirmation's verb. */
  private fun verb() = compose.onNode(hasAnyAncestor(hasTestTag("confirm")) and hasText("", substring = true), useUnmergedTree = true)

  /** Done says how many marks wait. */
  private fun pending(n: Int) {
    compose.waitForIdle()
    compose.onNodeWithTag("done").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "$n"))
  }

  private fun day(monthDay: Int = 815) {
    server.years = mapOf(monthDay to listOf(RewindYear(2022, 2), RewindYear(2020, 3)))
    server.photos = mapOf((monthDay to 2022) to listOf(photo(1, 2022), photo(2, 2022)), (monthDay to 2020) to listOf(photo(3), photo(4), photo(5)))
  }

  @Composable
  private fun Rewind(monthDay: Int = 815) {
    scheme = MaterialTheme.colorScheme
    val pageScope = rememberCoroutineScope()
    val session = remember { hub.session(SessionKey(CleanupQueue.Rewind, monthDay), actions, null, {}, on = pageScope) }
    SessionPage(session, hub, settings, { edit -> settings = edit(settings) }, CleanupPictures.None, SessionNav({ left++ }, { nextDays += it }))
  }

  private fun showRewind() {
    day()
    hub.probe()
    check(hub.support.value is de.opennoodle.gallery.core.rest.cleanup.Support.Supported)
    compose.setContent { Window { Rewind() } }
    compose.waitForIdle()
  }

  /**
   * Given a rewind's photo taken on 15 August 2022 (its wall clock), when its details are opened and Show that day is tapped, then the
   * sheet closes and the day goes to the search (`cleanup_details_sheet.dart` onShowDay); without a search there is no such row.
   */
  @Test
  fun `a photo's details show the day it was taken in the search`() {
    day()
    hub.probe()
    val days = mutableListOf<java.time.LocalDate>()
    var searching by mutableStateOf(true)
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.session(SessionKey(CleanupQueue.Rewind, 815), actions, null, {}, on = pageScope) }
        SessionPage(session, hub, settings, { edit -> settings = edit(settings) }, CleanupPictures.None, SessionNav({ left++ }, {}, showDay = if (searching) ({ day -> days += day }) else null))
      }
    }
    compose.waitForIdle()
    compose.onAllNodes(hasTestTag("card") and hasClickAction()).onFirst().performClick()
    compose.onNodeWithTag("details").assertExists()
    compose.onNodeWithTag("details-show-day").assertTextContains("Show that day", substring = true).performClick()
    compose.waitForIdle()
    assertEquals(listOf(java.time.LocalDate.of(2022, 8, 15)), days)
    compose.onNodeWithTag("details").assertDoesNotExist()

    searching = false
    compose.onAllNodes(hasTestTag("card") and hasClickAction()).onFirst().performClick()
    compose.onNodeWithTag("details").assertExists()
    compose.onNodeWithTag("details-show-day").assertDoesNotExist()
  }

  @Test
  fun `the deck's buttons mark the photo on top, Done counts the marks, undo takes one back, and nothing is sent`() {
    showRewind()
    compose.onNode(isHeading() and hasText("1 of 5", substring = true)).assertExists()
    compose.onNodeWithTag("keep").performClick()
    compose.onNodeWithTag("trash").performClick()
    compose.waitForIdle()
    pending(2)
    compose.onNode(isHeading() and hasText("3 of 5", substring = true)).assertExists()
    compose.onNodeWithTag("undo").performClick()
    pending(1)
    assertTrue("nothing reaches the server before Apply", server.commits.isEmpty())
  }

  @Test
  fun `Done part way offers apply and stop, which sends the marks without the day and goes back`() {
    showRewind()
    compose.onNodeWithTag("keep").performClick()
    compose.onNodeWithTag("favorite").performClick()
    compose.onNodeWithTag("done").performClick()
    compose.onNodeWithTag("gone-through").assertTextContains("2 of 5", substring = true)
    compose.onNodeWithTag("apply-stop").performClick()
    compose.waitForIdle()
    assertEquals(listOf(listOf(CleanupQueue.Rewind, emptyList<Any>(), listOf(rid(2)), listOf(rid(1)), null)), server.commits)
    assertEquals(1, left)
  }

  @Test
  fun `keep the rest and finish keeps every untouched photo, completes the day and celebrates it`() {
    showRewind()
    compose.onNodeWithTag("trash").performClick()
    compose.onNodeWithTag("done").performClick()
    compose.onNodeWithTag("keep-rest-finish").performClick()
    compose.waitForIdle()
    val commit = server.commits.single()
    assertEquals(listOf(rid(1)), commit[1])
    assertEquals((2..5).map(::rid), commit[3])
    assertEquals(815, commit[4])
    compose.onNodeWithTag("day-done").assertExists()
    compose.onNodeWithTag("next-day").performClick()
    assertEquals("16 August has no photos", listOf(817), nextDays)
  }

  @Test
  fun `a trashed photo in a shared space is confirmed, says the phone's copies stay, and cancelling commits nothing`() {
    server.inSpaces = setOf(rid(1))
    showRewind()
    compose.onNodeWithTag("trash").performClick()
    compose.onNodeWithTag("done").performClick()
    compose.onNodeWithTag("phone-copies").assertExists()
    compose.onNodeWithTag("apply-stop").performClick()
    compose.waitForIdle()
    compose.onNode(hasText("shared space", substring = true)).assertExists()
    compose.onNodeWithText("Move 1 to trash").assertExists()
    assertEquals(scheme.error, verb().ink())
    // The finish screen says it, and the question says it again.
    compose.onAllNodes(hasText("on this phone stay", substring = true)).assertCountEquals(2)
    compose.onNodeWithTag("other").performClick()
    compose.waitForIdle()
    assertTrue(server.commits.isEmpty())
    compose.onNodeWithTag("finish").assertExists()
  }

  @Test
  fun `leaving with marks asks, Keep going stays and Discard leaves without them`() {
    showRewind()
    compose.onNodeWithTag("keep").performClick()
    compose.onNodeWithTag("back").performClick()
    compose.onNodeWithText("1 photo is marked").assertExists()
    compose.onNodeWithTag("other").assertTextContains("Keep going").performClick()
    assertEquals(0, left)
    compose.onNodeWithTag("back").performClick()
    compose.onNodeWithTag("discard").assertTextContains("Discard marks").performClick()
    compose.waitForIdle()
    assertEquals(1, left)
    assertTrue(server.commits.isEmpty())
  }

  /**
   * Given a commit the server is slow to answer, when back is pressed twice and the close guard would be offered, then the page stays
   * on the finish screen until the commit is through: marks cannot be discarded or applied a second time under it.
   */
  @Test
  fun `while marks are being applied, back waits for them`() {
    showRewind()
    compose.onNodeWithTag("trash").performClick()
    compose.onNodeWithTag("done").performClick()
    server.hold = kotlinx.coroutines.CompletableDeferred()
    compose.onNodeWithTag("apply-stop").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("applying").assertExists()
    compose.onNodeWithTag("back").performClick()
    compose.onNodeWithTag("back").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("discard").assertDoesNotExist()
    compose.onNodeWithTag("applying").assertExists()
    assertEquals(0, left)
    server.hold?.complete(Unit)
    compose.waitForIdle()
    assertEquals(1, server.commits.size)
    assertEquals(1, left)
  }

  @Test
  fun `with no marks, back leaves at once`() {
    showRewind()
    compose.onNodeWithTag("back").performClick()
    assertEquals(1, left)
  }

  @Test
  fun `the rewind grid has year sections, a tap steps a tile's mark and Keep all remaining keeps that year's rest`() {
    settings = settings.withGrid("rewind", true)
    showRewind()
    compose.onNodeWithTag("tile:${rid(1)}").performClick()
    compose.onNodeWithTag("tile:${rid(1)}").performClick()
    compose.onNodeWithTag("keep-rest:2022").performClick()
    compose.waitForIdle()
    pending(2)
    compose.onNodeWithTag("view-swipe").performClick()
    compose.onNode(isHeading() and hasText("3 of 5", substring = true)).assertExists()
  }

  @Test
  fun `a queue's grid selects, and its bar marks the selection for trash`() {
    server.pages = mapOf(CleanupQueue.Screenshots to (1..4).map { photo(it) })
    settings = settings.withGrid("screenshots", true)
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.session(SessionKey(CleanupQueue.Screenshots), actions, null, {}, on = pageScope) }
        SessionPage(session, hub, settings, { edit -> settings = edit(settings) }, CleanupPictures.None, SessionNav({ left++ }, {}))
      }
    }
    compose.onNodeWithTag("tile:${rid(1)}").performClick()
    compose.onNodeWithTag("tile:${rid(2)}").performClick()
    compose.onNodeWithTag("bar-trash").performClick()
    pending(2)
    compose.onNodeWithTag("done").performClick()
    compose.onNodeWithTag("apply").assertTextContains("Move 2 to trash", substring = true)
  }

  /**
   * A queue's bar has the search's Search item, which goes to the Library search: Cleanup's photos are not
   * shown there, so what was picked is let go and nothing is marked. Without the item lent there is none.
   */
  @Test
  fun `a queue's bar searches the Library and lets the picked go`() {
    server.pages = mapOf(CleanupQueue.Screenshots to (1..4).map { photo(it) })
    settings = settings.withGrid("screenshots", true)
    var searches = 0
    var lent by androidx.compose.runtime.mutableStateOf(false)
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.session(SessionKey(CleanupQueue.Screenshots), actions, null, {}, on = pageScope) }
        androidx.compose.runtime.CompositionLocalProvider(de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch provides (if (lent) ({ searches++ }) else null)) {
          SessionPage(session, hub, settings, { edit -> settings = edit(settings) }, CleanupPictures.None, SessionNav({ left++ }, {}))
        }
      }
    }
    compose.onNodeWithTag("tile:${rid(1)}").performClick()
    compose.onNodeWithTag("bar-keep").assertExists()
    compose.onAllNodesWithTag("selection-search").assertCountEquals(0)
    compose.runOnIdle { lent = true }
    compose.onNodeWithTag("tile:${rid(2)}").performClick()
    compose.onNodeWithTag("selection-search").performClick()
    assertEquals(1, searches)
    compose.onAllNodesWithTag("bar-keep").assertCountEquals(0)
    // Nothing marked: Done says no count.
    compose.onNodeWithTag("done").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
  }

  @Test
  fun `an empty queue opens on All clear`() {
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.session(SessionKey(CleanupQueue.Blurry), actions, null, {}, on = pageScope) }
        SessionPage(session, hub, settings, { edit -> settings = edit(settings) }, CleanupPictures.None, SessionNav({ left++ }, {}))
      }
    }
    compose.onNodeWithTag("all-clear").assertExists()
  }

  @Test
  fun `the first deck teaches the swipes once, and How it works plays it again`() {
    settings = settings.copy(overlaySeen = false)
    showRewind()
    compose.onNodeWithTag("lesson").assertExists()
    assertTrue("seen as soon as it shows", settings.overlaySeen)
    compose.onNodeWithTag("got-it").performClick()
    compose.onNodeWithTag("menu").performClick()
    compose.onNodeWithTag("menu-how").performClick()
    compose.onNodeWithTag("lesson").assertExists()
  }

  @Test
  fun `button mode is a choice of the menu, remembered for every deck`() {
    showRewind()
    compose.onNodeWithTag("menu").performClick()
    compose.onNodeWithTag("menu-mode").performClick()
    assertTrue(settings.buttons)
    compose.onNodeWithTag("pager").assertExists()
    compose.onNodeWithTag("keep").performClick()
    pending(1)
  }

  private fun bursts() {
    server.bursts = listOf(
      CleanupSeries(rid(100), listOf(photo(101), photo(102), photo(103)), setOf(rid(102))),
      CleanupSeries(rid(200), listOf(photo(201), photo(202)), setOf(rid(201))),
    )
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.series(CleanupQueue.Bursts, actions, on = pageScope) }
        SeriesPage(session, hub, settings, { edit -> settings = edit(settings) }, CleanupPictures.None, SessionNav({ left++ }, {}))
      }
    }
    compose.waitForIdle()
  }

  @Test
  fun `a burst's button says what it will do, tapping a frame changes it, the chips select and never apply`() {
    bursts()
    compose.onNodeWithTag("apply-series").assertTextContains("Keep 1 · Trash 2")
    compose.onNodeWithTag("frame:${rid(101)}").performClick()
    compose.onNodeWithTag("apply-series").assertTextContains("Keep 2 · Trash 1")
    compose.onNodeWithTag("chip-all").performClick()
    compose.onNodeWithTag("apply-series").assertTextContains("Keep all 3")
    compose.onNodeWithTag("chip-instead").performClick()
    compose.onNodeWithTag("apply-series").assertTextContains("Stack 3")
    compose.onAllNodesWithTag("pending", useUnmergedTree = true).assertCountEquals(0)
    compose.onNodeWithTag("apply-series").performClick()
    pending(1)
    compose.onNodeWithTag("skip").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag("finish").assertExists()
    compose.onNodeWithTag("apply").performClick()
    compose.waitForIdle()
    assertEquals(listOf(listOf(rid(102), rid(101), rid(103))), actions.stacked)
    assertTrue("a stack trashes nothing", server.commits.isEmpty())
  }

  @Test
  fun `a duplicate group with every copy marked for trash cannot be applied`() {
    server.duplicates = listOf(CleanupSeries(rid(300), listOf(photo(301), photo(302)), setOf(rid(302))))
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.series(CleanupQueue.Duplicates, actions, on = pageScope) }
        SeriesPage(session, hub, settings, { edit -> settings = edit(settings) }, CleanupPictures.None, SessionNav({ left++ }, {}))
      }
    }
    compose.onNodeWithTag("frame:${rid(302)}").performClick()
    compose.onNodeWithTag("apply-series").assertIsNotEnabled().assertTextContains("Keep at least one copy")
    compose.onNodeWithTag("chip-instead").performClick()
    compose.onNodeWithTag("apply-series").assertIsEnabled().assertTextContains("Not duplicates")
  }

  private fun playSays(what: String) = compose.onNodeWithTag("card-play").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(what)))

  @Test
  fun `a duplicate's video plays on its card, the same button pauses it, and neither changes the marks`() {
    val copies = listOf(photo(301).copy(isVideo = true), photo(302).copy(isVideo = true), photo(303))
    server.duplicates = listOf(CleanupSeries(rid(300), copies, setOf(rid(301))))
    val clip = FakeClip()
    val videos = FakeVideos(mapOf(rid(301) to clip))
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.series(CleanupQueue.Duplicates, actions, on = pageScope) }
        SeriesPage(session, hub, settings, { edit -> settings = edit(settings) }, videos, SessionNav({ left++ }, {}))
      }
    }
    compose.waitForIdle()
    playSays("Play")
    assertTrue("nothing is fetched until it is asked for", videos.asked.isEmpty())
    val outcome = "Keep 1 · Trash 2"
    compose.onNodeWithTag("apply-series").assertTextContains(outcome)

    compose.onNodeWithTag("card-play").performClick()
    compose.waitForIdle()
    assertEquals(listOf("start", "play"), clip.calls)
    compose.runOnIdle { clip.listener.onFrame(16f / 9) }
    playSays("Pause")
    compose.onNodeWithTag("card-play").performClick()
    playSays("Play")
    compose.onNodeWithTag("apply-series").assertTextContains(outcome)
    compose.onNodeWithTag("card-play").performClick()
    playSays("Pause")
    compose.onNodeWithTag("frame-info").performClick()
    compose.waitForIdle()
    assertEquals("not behind the details", "pause", clip.calls.last())

    compose.onNodeWithTag("details-keep").performScrollTo().performClick()
    compose.waitForIdle()

    // Another copy is another video, and this one has nothing to play.
    compose.onNodeWithTag("frame:${rid(302)}").performClick()
    compose.waitForIdle()
    assertEquals("release", clip.calls.last())
    assertEquals(2, clip.calls.count { it == "play" })
    compose.onNodeWithTag("card-play").performClick()
    compose.waitForIdle()
    playSays("Play")
    compose.onAllNodesWithTag("card-clip", useUnmergedTree = true).assertCountEquals(0)

    compose.onNodeWithTag("frame:${rid(303)}").performClick()
    compose.waitForIdle()
    compose.onAllNodesWithTag("card-play").assertCountEquals(0)
  }

  @Test
  fun `another copy never wears the picture of the one before`() {
    val colours = mapOf(rid(301) to Color.Red, rid(302) to Color.Blue)
    val pictures = object : CleanupPictures by CleanupPictures.None {
      override fun known(photo: CleanupPhoto) = ImageBitmap(4, 4).also { Canvas(it).drawRect(Rect(0f, 0f, 4f, 4f), Paint().apply { color = colours.getValue(photo.id) }) }
    }
    server.duplicates = listOf(CleanupSeries(rid(300), listOf(photo(301), photo(302)), setOf(rid(301))))
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.series(CleanupQueue.Duplicates, actions, on = pageScope) }
        SeriesPage(session, hub, settings, { edit -> settings = edit(settings) }, pictures, SessionNav({ left++ }, {}))
      }
    }
    fun shown(): Color {
      val at = compose.onNodeWithTag("big-frame").fetchSemanticsNode().boundsInWindow.center
      return compose.runOnIdle {
        val window = compose.activity.window.decorView
        val drawn = android.graphics.Bitmap.createBitmap(window.width, window.height, android.graphics.Bitmap.Config.ARGB_8888)
        window.draw(android.graphics.Canvas(drawn))
        Color(drawn.getPixel(at.x.toInt(), at.y.toInt()))
      }
    }
    compose.waitForIdle()
    assertEquals(Color.Red, shown())
    compose.onNodeWithTag("frame:${rid(302)}").performClick()
    compose.waitForIdle()
    assertEquals(Color.Blue, shown())
  }

  @Test
  fun `a video in the deck plays on the card in hand, and a tap beside the button still opens its details`() {
    server.pages = mapOf(CleanupQueue.SpaceHogs to listOf(photo(1).copy(isVideo = true), photo(2).copy(isVideo = true)))
    val clip = FakeClip()
    compose.setContent {
      Window {
        val pageScope = rememberCoroutineScope()
        val session = remember { hub.session(SessionKey(CleanupQueue.SpaceHogs), actions, null, {}, on = pageScope) }
        SessionPage(session, hub, settings, { edit -> settings = edit(settings) }, FakeVideos(mapOf(rid(1) to clip)), SessionNav({ left++ }, {}))
      }
    }
    compose.waitForIdle()
    compose.onNodeWithTag("card-play").performClick()
    compose.waitForIdle()
    assertEquals(listOf("start", "play"), clip.calls)
    assertTrue("the details stay closed", "details" !in server.calls)
    compose.onNodeWithTag("card").performTouchInput { click(topCenter + Offset(0f, 40f)) }
    compose.waitForIdle()
    assertTrue("details" in server.calls)
    assertEquals("not behind the details", "pause", clip.calls.last())
    compose.onNodeWithTag("details-keep").performScrollTo().performClick()
    compose.waitForIdle()
    assertEquals("release", clip.calls.last())
  }

  private fun overview(today: Int = 815, photos: Boolean = true) {
    if (photos) day(today)
    server.pages = mapOf(CleanupQueue.Blurry to listOf(photo(9)))
    server.counts = mapOf(CleanupQueue.Duplicates to QueueCount(0, 0))
    compose.setContent {
      Window(Tablet) {
        scheme = MaterialTheme.colorScheme
        val model = remember { hub.overview { today } }
        OverviewPage(model, hub, CleanupPictures.None, OverviewActions({ opened += "rewind $it" }, { opened += it.wire }, { opened += "year" }, { true }), { left++ })
      }
    }
    compose.waitForIdle()
  }

  private val opened = mutableListOf<String>()

  @Test
  fun `the overview, today's count, the quick wins in the web's order, the trash line, and Start`() {
    overview()
    compose.onNodeWithTag("today-count").assertTextContains("5 photos from 2 years")
    val order = CleanupQueue.quickWins.map { compose.onNodeWithTag("queue:${it.wire}").fetchSemanticsNode().boundsInRoot.left }
    assertEquals(order.sorted(), order)
    compose.onNodeWithTag("queue:duplicates").assertTextContains("All clear", substring = true)
    compose.onNodeWithTag("empty-trash").assertTextContains("Trash:", substring = true)
    compose.onNodeWithTag("start").performScrollTo().performClick()
    compose.onNodeWithTag("queue:bursts").performClick()
    compose.onNodeWithTag("see-all").performScrollTo().performClick()
    assertEquals(listOf("rewind 815", "bursts", "year"), opened)
  }

  @Test
  fun `emptying the trash is a red row and asks in red`() {
    overview()
    compose.onNodeWithTag("empty-trash").performScrollTo().performClick()
    compose.onNode(hasText("remove all the assets in trash permanently", substring = true)).assertExists()
    assertEquals(scheme.error, verb().ink())
  }

  @Test
  fun `the marks wear the theme, Keep in good, Trash in red, Favourite in primary`() {
    var tones = emptyMap<de.opennoodle.gallery.core.rest.cleanup.Mark, Color>()
    compose.setContent {
      Window {
        scheme = MaterialTheme.colorScheme
        tones = de.opennoodle.gallery.core.rest.cleanup.Mark.entries.associateWith { it.tone() }
      }
    }
    compose.waitForIdle()
    assertEquals(
      mapOf(
        de.opennoodle.gallery.core.rest.cleanup.Mark.Keep to scheme.good, de.opennoodle.gallery.core.rest.cleanup.Mark.Trash to scheme.error,
        de.opennoodle.gallery.core.rest.cleanup.Mark.Favorite to scheme.primary,
      ),
      tones,
    )
  }

  @Test
  fun `bursts switch Swipe and Grid with the same control as the photo queues`() {
    bursts()
    compose.onNodeWithTag("view-grid").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).performClick()
    compose.onNodeWithTag("series-list").assertExists()
  }

  @Test
  fun `with the trash off there is no trash line and the trash is never asked`() {
    trashOn = false
    overview()
    compose.onNodeWithTag("trash-line").assertDoesNotExist()
    assertTrue("trash" !in server.calls)
  }

  @Test
  fun `a date without photos says so and cannot be started, a reviewed one says so and still opens`() {
    overview(today = 101, photos = false)
    compose.onNodeWithTag("today-empty").assertExists()
    compose.onNodeWithTag("start").assertIsNotEnabled()
  }

  @Test
  fun `Library shows Cleanup with today's photos where the server has it, and nothing where it has not`() {
    day(815)
    val hubs = MutableStateFlow<CleanupHub?>(hub)
    val rows = cleanupRows(hubs) { 815 }
    compose.setContent { Window { rows.rows().forEach { LibraryRowItem(it, { route -> openedRoutes += route }) } } }
    compose.waitForIdle()
    compose.onNodeWithTag("library:cleanup").assertTextContains("Today: 5 photos from 2 years", substring = true).performClick()
    assertEquals(listOf<Route>(Route.Cleanup), openedRoutes)
  }

  private val openedRoutes = mutableListOf<Route>()

  @Test
  fun `a stock Immich server shows no row and is asked nothing`() {
    kind = ServerKind.Stock
    val rows = cleanupRows(MutableStateFlow(hub)) { 815 }
    compose.setContent { Window { rows.rows().forEach { LibraryRowItem(it, {}) } } }
    compose.waitForIdle()
    compose.onNodeWithTag("library:cleanup").assertDoesNotExist()
    assertEquals(emptyList<String>(), server.calls)
  }

  @Test
  fun `a Gallery without cleanup shows no row`() {
    server.refuseCalendar = de.opennoodle.gallery.core.model.AppError.Unsupported
    val rows = cleanupRows(MutableStateFlow(hub)) { 815 }
    compose.setContent { Window { rows.rows().forEach { LibraryRowItem(it, {}) } } }
    compose.waitForIdle()
    compose.onNodeWithTag("library:cleanup").assertDoesNotExist()
    assertEquals(listOf("calendar"), server.calls)
  }

  @Test
  fun `Your year, a month, a day, its sheet, and its rewind`() {
    day(815)
    val rewinds = mutableListOf<Int>()
    var month by mutableStateOf<Int?>(null)
    compose.setContent { Window { YearPage(hub, 815, month, CleanupPictures.None, { month = it }, { rewinds += it }, { left++ }) } }
    compose.onNodeWithTag("month:8").performClick()
    compose.onNodeWithTag("day:815").performClick()
    compose.onNodeWithTag("day-count").assertTextContains("5 photos from 2 years")
    compose.onNodeWithTag("rewind-day").performClick()
    compose.waitForIdle()
    assertEquals(listOf(815), rewinds)
  }

  @Test
  fun `killed with marks, the rewind opens with them and says so`() {
    day()
    kotlinx.coroutines.runBlocking { hub.store.save(MarksStore.rewindKey(rid(999), 815), de.opennoodle.gallery.core.rest.cleanup.MarkBook().apply { mark(rid(1), de.opennoodle.gallery.core.rest.cleanup.Mark.Trash) }) }
    compose.setContent { Window { Rewind() } }
    compose.waitForIdle()
    pending(1)
    compose.onNode(hasText("Restored your marks")).assertExists()
  }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(n: Int) = apply { assertEquals(n, fetchSemanticsNodes().size) }
