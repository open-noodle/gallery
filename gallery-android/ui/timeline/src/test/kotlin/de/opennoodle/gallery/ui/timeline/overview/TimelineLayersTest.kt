package de.opennoodle.gallery.ui.timeline.overview

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.RowSuccessors
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabTap
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Years, Months and All over one list, with a grid that stands in for the Photos grid. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class TimelineLayersTest {
  @get:Rule val compose = createComposeRule()
  private val list = months(2025, 2012)
  private val stage = Stage(list)
  private val state get() = stage.kept
  private fun index() = OverviewIndex.of(stage.snapshot!!)

  private fun show() {
    compose.setContent { stage.Show() }
    compose.waitForIdle()
  }

  private fun choose(grouping: Grouping) {
    compose.runOnIdle { state.choose(grouping) }
    compose.waitForIdle()
  }

  private fun <T> idle(what: () -> T): T = compose.runOnIdle(what)

  private fun monthRead(): Span = idle { state.months!!.scroll.first()!!.span }
  private fun yearRead(): Span = idle { state.years!!.scroll.first()!!.span }

  private fun scrollMonths(to: Span) = idle {
    // A finger's way: the listener hears it.
    val view = state.months!!
    val card = view.scroll.places!!.cards.first { !it.isHeading && it.span.month == to.month }
    view.scrubTo((view.scroll.placeOf(card.span.start) / view.scroll.most).coerceIn(0f, 1f))
  }.also { compose.waitForIdle() }

  @Test fun `it begins in All, with nothing above it`() {
    show()
    assertEquals(Grouping.All, state.current)
    assertFalse(stage.isCovered)
    assertEquals(android.view.View.INVISIBLE, idle { state.months!!.visibility })
  }

  // ---- a finger that scrolls

  @Test fun `a finger that scrolls is told of once a drag, in All, Months and Years, and nothing else is`() {
    var drags = 0
    compose.setContent { CompositionLocalProvider(LocalTimelineDrag provides { drags++ }) { stage.Show() } }
    compose.waitForIdle()
    fun touch(what: androidx.compose.ui.test.TouchInjectionScope.() -> Unit): Int {
      drags = 0
      compose.onNodeWithTag("window").performTouchInput(what)
      compose.waitForIdle()
      return drags
    }
    for (grouping in listOf(Grouping.All, Grouping.Months, Grouping.Years)) {
      choose(grouping)
      assertEquals("$grouping", 1, touch { down(center); repeat(5) { moveBy(Offset(0f, -40f), 20) }; up() })
      assertEquals("$grouping, back up", 1, touch { down(center); repeat(5) { moveBy(Offset(0f, 40f), 20) }; up() })
      assertEquals("$grouping, a finger held still first selects", 0, touch { down(center); moveBy(Offset(0f, -2f), 900); moveBy(Offset(0f, -80f), 20); up() })
      assertEquals("$grouping, two fingers zoom", 0, touch { down(0, center); down(1, center + Offset(60f, 0f)); moveBy(0, Offset(0f, -60f), 20); up(0); up(1) })
    }
    choose(Grouping.All)
    stage.taps = 0
    assertEquals("a tap", 0, touch { down(center); up() })
    assertEquals("which still reaches the photos", 1, stage.taps)
    // The app's own scroll.
    drags = 0
    choose(Grouping.Months)
    scrollMonths(index().months[60])
    assertEquals(0, drags)
  }

  // ---- the place they share

  @Test fun `from All, Months is at the photo that is read and Years at its year`() {
    show()
    stage.all.at = index().months[47].start + 2
    choose(Grouping.Months)
    assertEquals(index().months[47].month, monthRead().month)
    choose(Grouping.Years)
    assertEquals(index().months[47].year, yearRead().year)
  }

  @Test fun `looking at Months and Years moves nothing in All`() {
    show()
    stage.all.at = index().months[47].start + 2
    choose(Grouping.Months)
    choose(Grouping.Years)
    choose(Grouping.All)
    assertTrue(stage.all.shown.isEmpty())
  }

  @Test fun `scrolled in Months, All goes to the first photo of what is read`() {
    show()
    choose(Grouping.Months)
    scrollMonths(index().months[60])
    val span = monthRead()
    choose(Grouping.All)
    assertEquals(listOf(span.start), stage.all.shown)
  }

  @Test fun `scrolled away and back within the month that was read, All stays`() {
    show()
    stage.all.at = index().months[47].start + 2
    choose(Grouping.Months)
    // Over and back is the user's way to another photo of the same month: its first.
    scrollMonths(index().months[60])
    scrollMonths(index().months[47])
    val span = monthRead()
    choose(Grouping.All)
    assertEquals(listOf(span.start), stage.all.shown)
  }

  @Test fun `scrolling inside the card that is read keeps the finer place`() {
    show()
    stage.all.at = index().months[47].start + 2
    choose(Grouping.Months)
    idle { state.moved(index().months[47]) }
    choose(Grouping.All)
    assertTrue(stage.all.shown.isEmpty())
  }

  @Test fun `scrolled in Years, Months follows`() {
    show()
    choose(Grouping.Years)
    idle { state.years!!.let { it.scrubTo(it.scroll.placeOf(index().years[6].start) / it.scroll.most) } }
    val year = yearRead()
    choose(Grouping.Months)
    assertEquals(year.year, monthRead().year)
  }

  @Test fun `a month that was looked at and left is found where it was left`() {
    show()
    stage.all.at = index().months[47].start
    choose(Grouping.Months)
    idle { state.months!!.scroll.moveTo(state.months!!.scroll.y + 31f) }
    val y = idle { state.months!!.scroll.y }
    choose(Grouping.All)
    choose(Grouping.Months)
    assertEquals(y, idle { state.months!!.scroll.y }, 0f)
  }

  @Test fun `what lies above Years and Months is told how far each has scrolled, whoever moved it`() {
    show()
    choose(Grouping.Months)
    idle { state.months!!.scrubTo(.5f) }
    compose.waitForIdle()
    val months = idle { state.months!!.scroll.y }
    assertTrue(months > 0f)
    assertEquals(months, idle { state.offsetOf(Grouping.Months) }, 0f)
    choose(Grouping.Years)
    idle { state.years!!.scrubTo(.25f) }
    compose.waitForIdle()
    val years = idle { state.years!!.scroll.y }
    assertTrue(years > 0f)
    assertEquals(years, idle { state.offsetOf(Grouping.Years) }, 0f)
    assertEquals(months, idle { state.offsetOf(Grouping.Months) }, 0f)
  }

  // ---- going down

  @Test fun `a year opens Months at its first month, a month opens All at its first photo`() {
    show()
    choose(Grouping.Years)
    val year = index().years[4]
    idle { state.open(year.start, Offset(100f, 200f)) }
    compose.waitForIdle()
    assertEquals(Grouping.Months, state.current)
    assertEquals(year.year, monthRead().year)
    assertEquals(index().months[index().monthsOf(4).first].month, monthRead().month)
    assertEquals("it grows from the finger", Offset(100f, 200f), state.focus)
    val month = index().months[index().monthsOf(4).first + 3]
    idle { state.open(month.start, Offset(5f, 6f)) }
    compose.waitForIdle()
    assertEquals(Grouping.All, state.current)
    assertEquals(listOf(month.start), stage.all.shown)
  }

  @Test fun `a bar of a year opens Months at its month`() {
    show()
    choose(Grouping.Years)
    val month = index().months[index().monthsOf(4).first + 5]
    idle { state.open(month.start, Offset.Zero) }
    compose.waitForIdle()
    assertEquals(month.month, monthRead().month)
  }

  @Test fun `the year that is read already opens where All was`() {
    show()
    stage.all.at = index().months[47].start
    choose(Grouping.Years)
    idle { state.open(index().years[index().yearAt(stage.all.at)].start, Offset.Zero) }
    compose.waitForIdle()
    assertEquals("a tap says the year, not the month", index().years[index().yearAt(stage.all.at)].start, monthRead().start)
  }

  @Test fun `the pill grows from the middle`() {
    show()
    choose(Grouping.Years)
    idle { state.open(0, Offset(9f, 9f)) }
    choose(Grouping.All)
    assertEquals(Offset.Unspecified, state.focus)
  }

  // ---- the list changes

  @Test fun `photos that come in leave what is read`() {
    show()
    stage.all.at = index().months[47].start
    choose(Grouping.Months)
    val month = monthRead().month
    stage.snapshot = months(2027, 2012)
    compose.waitForIdle()
    assertEquals(month, monthRead().month)
    scrollMonths(index().months.first { it.month == month - 2 })
    choose(Grouping.All)
    assertEquals(index().months.first { it.month == monthRead().month }.start, stage.all.shown.single())
  }

  @Test fun `an uploaded photo that gave way to another row is followed`() {
    val days = IntArray(6) { day(2025, 6 - it) }
    stage.snapshot = listOf(days, keys = longArrayOf(60, 50, 40, 30, 20, 10))
    show()
    stage.all.at = 3
    choose(Grouping.Months)
    stage.snapshot = listOf(days, keys = longArrayOf(61, 51, 41, 31, 21, 11), successors = RowSuccessors(longArrayOf(30), longArrayOf(31)))
    compose.waitForIdle()
    assertEquals(31L, idle { state.shared!!.row.low })
    assertEquals(2, monthRead().monthOfYear)
  }

  @Test fun `a photo that is deleted gives its place to the next`() {
    val days = IntArray(6) { day(2025, 6 - it) }
    stage.snapshot = listOf(days, keys = longArrayOf(60, 50, 40, 30, 20, 10))
    show()
    stage.all.at = 3
    choose(Grouping.Months)
    stage.snapshot = listOf(intArrayOf(days[0], days[1], days[2], days[4], days[5]), keys = longArrayOf(60, 50, 40, 20, 10))
    compose.waitForIdle()
    assertEquals(20L, idle { state.shared!!.row.low })
  }

  @Test fun `another list starts at the top`() {
    show()
    stage.all.at = index().months[47].start
    choose(Grouping.Months)
    stage.list = "Personal"
    stage.snapshot = months(2024, 2015)
    compose.waitForIdle()
    assertEquals(0f, idle { state.months!!.scroll.y }, 0f)
    stage.all.at = 0
    choose(Grouping.All)
    assertTrue(stage.all.shown.isEmpty())
  }

  @Test fun `an order of the upload has years and months of that`() {
    stage.snapshot = listOf(intArrayOf(day(2025, 5), day(2024, 1)), order = TimelineOrder.LastAddedFirst)
    show()
    choose(Grouping.Years)
    assertEquals(2025, yearRead().year)
  }

  @Test fun `nothing there, and then something`() {
    stage.snapshot = null
    show()
    choose(Grouping.Months)
    assertTrue(idle { state.months!!.isLoading })
    stage.snapshot = listOf(IntArray(0))
    compose.waitForIdle()
    assertNull(idle { state.months!!.scroll.first() })
    stage.snapshot = list
    compose.waitForIdle()
    assertEquals(0, monthRead().start)
  }

  // ---- coming back

  @Test fun `the process ends in Months, and it comes back to the same photo, All following`() {
    val tester = StateRestorationTester(compose)
    tester.setContent { stage.Show(rememberOverviewState()) }
    compose.waitForIdle()
    stage.all.at = index().months[47].start + 2
    choose(Grouping.Months)
    idle { state.months!!.stepColumns(1) }
    compose.waitForIdle()
    scrollMonths(index().months[61])
    val month = monthRead().month
    val place = idle { state.months!!.place }
    stage.all.at = 0
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertEquals(Grouping.Months, state.current)
    assertEquals(month, monthRead().month)
    assertEquals(place, idle { state.months!!.place })
    assertEquals(2, idle { state.months!!.columns })
    choose(Grouping.All)
    assertEquals(1, stage.all.shown.size)
    assertEquals(month, index().months[index().monthAt(stage.all.shown.single())].month)
  }

  @Test fun `looked at only, the end of the process moves nothing in All either`() {
    val tester = StateRestorationTester(compose)
    tester.setContent { stage.Show(rememberOverviewState()) }
    compose.waitForIdle()
    stage.all.at = 900
    choose(Grouping.Years)
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    assertEquals(Grouping.Years, state.current)
    choose(Grouping.All)
    assertTrue(stage.all.shown.isEmpty())
  }

  @Test fun `turned, Months is at the same card`() {
    show()
    stage.all.at = index().months[47].start
    choose(Grouping.Months)
    val month = monthRead().month
    stage.size = DpSize(900.dp, 411.dp)
    compose.waitForIdle()
    assertEquals(month, monthRead().month)
    choose(Grouping.All)
    assertTrue(stage.all.shown.isEmpty())
  }

  // ---- motion

  private fun begin(to: Grouping) = compose.runOnUiThread {
    state.choose(to)
    Snapshot.sendApplyNotifications()
  }

  private fun depths(from: Grouping, to: Grouping, reduced: Boolean = false): List<Float> {
    stage.reduced = reduced
    show()
    choose(from)
    compose.mainClock.autoAdvance = false
    begin(to)
    return List(60) {
      compose.mainClock.advanceTimeByFrame()
      state.depth.value
    }
  }

  @Test fun `one spring goes through the depths and ends there`() {
    val depths = depths(Grouping.All, Grouping.Years)
    assertTrue(depths.zipWithNext().count { (a, b) -> b < a } > 20)
    assertTrue(depths.any { it > .4f && it < 1.6f })
    assertEquals(0f, depths.last(), .02f)
  }

  @Test fun `between All and Years there is nothing but the two`() {
    for ((from, to) in listOf(Grouping.All to Grouping.Years, Grouping.Years to Grouping.All)) {
      if (from == Grouping.All) show() else compose.mainClock.autoAdvance = true
      compose.waitForIdle()
      compose.mainClock.autoAdvance = false
      begin(to)
      var both = 0
      repeat(120) { frame ->
        compose.mainClock.advanceTimeByFrame()
        val months = state.months!!.visibility == android.view.View.VISIBLE
        val years = state.years!!.visibility == android.view.View.VISIBLE
        assertFalse("$to, frame $frame: Months is drawn", months)
        assertTrue("$to, frame $frame: nothing is drawn", years || !stage.isCovered)
        if (years && !stage.isCovered) both++
      }
      assertTrue("$to: $both frames of both", both > 5)
      assertEquals(to.ordinal.toFloat(), state.depth.value, 0f)
      assertFalse(state.isDirect)
    }
    // And Months lies where it always does.
    begin(Grouping.Months)
    repeat(120) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(1f, state.depth.value, .001f)
  }

  @Test fun `on the way between All and Years, Months is chosen`() {
    show()
    compose.mainClock.autoAdvance = false
    begin(Grouping.Years)
    repeat(6) { compose.mainClock.advanceTimeByFrame() }
    assertTrue(state.isDirect)
    val half = state.depth.value
    begin(Grouping.Months)
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeByFrame()
    assertFalse(state.isDirect)
    assertEquals("as deep as it was", half * 2, state.depth.value, .5f)
    repeat(120) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(1f, state.depth.value, .001f)
    assertEquals(android.view.View.VISIBLE, state.months!!.visibility)
  }

  @Test fun `interrupted, it goes back from where it is with the speed it has`() {
    show()
    compose.mainClock.autoAdvance = false
    begin(Grouping.Years)
    repeat(8) { compose.mainClock.advanceTimeByFrame() }
    val at = state.depth.value
    val speed = state.depth.velocity
    assertTrue(at < 2f && speed < 0f)
    begin(Grouping.All)
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeByFrame()
    assertTrue("no jump: $at ${state.depth.value}", kotlin.math.abs(state.depth.value - at) < .3f)
    assertTrue("it still goes on a little", state.depth.value <= at)
    repeat(120) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(2f, state.depth.value, .001f)
  }

  @Test fun `reduced, nothing swells and it only fades`() {
    val depths = depths(Grouping.Months, Grouping.Years, reduced = true)
    assertTrue(depths.first() < 1f || depths[2] < 1f)
    assertEquals(0f, depths[20], 0f)
    for (past in listOf(-1f, -.4f, .3f, 1f)) assertEquals(1f, layerScale(past, reduced = true), 0f)
  }

  @Test fun `what is gone through swells and fades, what lies under it waits a little smaller`() {
    assertEquals(1.7f, layerScale(1f, false), 0f)
    assertEquals(.88f, layerScale(-1f, false), .001f)
    assertEquals(1f, layerScale(0f, false), 0f)
    assertEquals(1f, layerAlpha(0f), 0f)
    assertEquals(0f, layerAlpha(.8f), 0f)
    assertEquals(1f, layerAlpha(-.9f), 0f)
    assertEquals("wholly covered it is not drawn", 0f, layerAlpha(-1f), 0f)
    assertEquals(0f, layerAlpha(-2f), 0f)
  }

  @Test fun `covered, All is told and the cards ask for nothing`() {
    show()
    choose(Grouping.Months)
    assertTrue(stage.isCovered)
    assertFalse(idle { state.months!!.hold })
    assertTrue(idle { state.years!!.hold })
    assertEquals(android.view.View.INVISIBLE, idle { state.years!!.visibility })
    choose(Grouping.All)
    assertFalse(stage.isCovered)
    assertTrue(idle { state.months!!.hold })
  }

  @Test fun `on the way it is drawn`() {
    show()
    compose.mainClock.autoAdvance = false
    begin(Grouping.Months)
    repeat(6) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(android.view.View.VISIBLE, state.months!!.visibility)
    assertFalse("All still shows under it", stage.isCovered)
  }

  // ---- touches and screen readers

  private fun tapWindow(x: Float, y: Float) {
    compose.onNodeWithTag("window").performTouchInput {
      down(Offset(x, y))
      advanceEventTime(60)
      up()
    }
    compose.waitForIdle()
  }

  @Test fun `a touch is of the view that is shown, whatever lies over it`() {
    show()
    tapWindow(200f, 450f)
    assertEquals(1, stage.taps)
    choose(Grouping.Months)
    tapWindow(200f, 300f)
    assertEquals("a card of Months, under Years", Grouping.All, state.current)
    assertEquals(1, stage.taps)
    tapWindow(200f, 450f)
    assertEquals("and All again", 2, stage.taps)
    choose(Grouping.Years)
    tapWindow(200f, 200f)
    assertEquals(Grouping.Months, state.current)
    assertEquals(2, stage.taps)
  }

  @Test fun `on the way a touch is of the view it goes to`() {
    show()
    choose(Grouping.Months)
    compose.mainClock.autoAdvance = false
    begin(Grouping.All)
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    compose.onNodeWithTag("window").performTouchInput {
      down(Offset(200f, 450f))
      advanceEventTime(60)
      up()
    }
    repeat(5) { compose.mainClock.advanceTimeByFrame() }
    assertEquals(1, stage.taps)
    assertEquals(Grouping.All, state.current)
  }

  @Test fun `what is covered is not there for a screen reader`() {
    show()
    compose.onNodeWithTag("all").assertExists()
    choose(Grouping.Months)
    compose.onNodeWithTag("all").assertDoesNotExist()
    compose.onNodeWithTag("months").assertExists()
    compose.onNodeWithTag("years").assertDoesNotExist()
  }

  @Test fun `nothing lies in front of what is shown for a screen reader to take instead`() {
    show()
    for (grouping in Grouping.entries) {
      choose(grouping)
      val there = compose.onNodeWithTag("window", useUnmergedTree = true).fetchSemanticsNode().children.filter { it.layoutInfo.isPlaced }
      val tags = (there + there.flatMap { it.children }).mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
      assertEquals("$grouping", 1, there.size)
      assertEquals(listOf(if (grouping == Grouping.All) "all" else grouping.name.lowercase()), tags)
    }
  }

  // ---- in the shell

  private val host = TabHost(Tab.Photos, DockFold(1f)).apply { isShown = true }
  private val back = BackOrder()
  private var title: TabTitle? = null

  private fun showInTab(onAgain: (() -> Unit)? = null) {
    compose.setContent {
      stage.Show { index ->
        CompositionLocalProvider(LocalBackOrder provides back) { title = rememberOverviewInTab(host, stage.state, index, stage.flags, onAgain) }
      }
    }
    compose.waitForIdle()
  }

  @Test fun `a tab that answers a second tap itself is the only one that does`() {
    stage.reduced = true
    var agains = 0
    showInTab { agains++ }
    choose(Grouping.Months)
    scrollMonths(index().months[60])
    val y = idle { state.months!!.scroll.y }
    assertTrue(y > 0f)
    compose.runOnIdle { host.tap(TabTap(again = true)) }
    compose.waitForIdle()
    assertEquals(1, agains)
    assertEquals("the Months stay where they were", y, idle { state.months!!.scroll.y }, 0f)
  }

  @Test fun `the dock's Years, Months, All is this page's`() {
    showInTab()
    assertEquals(Grouping.All, host.grouping!!.current)
    compose.runOnIdle { host.grouping!!.choose(Grouping.Years) }
    compose.waitForIdle()
    assertEquals(Grouping.Years, state.current)
    assertEquals("Years", title!!.text)
  }

  @Test fun `the header says the year that is read, and follows it`() {
    showInTab()
    choose(Grouping.Months)
    assertEquals("2025", title!!.text)
    scrollMonths(index().months[60])
    compose.mainClock.advanceTimeBy(500)
    compose.waitForIdle()
    assertEquals("${monthRead().year}", title!!.text)
  }

  @Test fun `tapped again, the tab goes to its top, and All is told`() {
    stage.reduced = true
    stage.all.at = index().months[47].start
    showInTab()
    choose(Grouping.Months)
    scrollMonths(index().months[60])
    // Come back to from another tab, it stays where it was.
    compose.runOnIdle { host.tap(TabTap(again = false)) }
    compose.waitForIdle()
    assertTrue(idle { state.months!!.scroll.y } > 0f)
    compose.runOnIdle { host.tap(TabTap(again = true)) }
    compose.waitForIdle()
    assertEquals(0f, idle { state.months!!.scroll.y }, 0f)
    choose(Grouping.All)
    assertEquals(listOf(0), stage.all.shown)
  }

  @Test fun `back leaves the tab, unless the owner wants it to step up`() {
    showInTab()
    choose(Grouping.Years)
    assertNull(back.next)
    stage.flags = OverviewFlags(backSteps = true)
    compose.waitForIdle()
    assertEquals(BackLayer.Page, back.next)
    compose.runOnIdle { runBlocking { back.go(emptyFlow()) } }
    compose.waitForIdle()
    assertEquals(Grouping.Months, state.current)
    choose(Grouping.All)
    assertNull(back.next)
  }

  @Test fun `scrolling folds the dock, looking does not`() {
    show()
    stage.all.at = index().months[47].start
    choose(Grouping.Months)
    assertTrue(stage.scrolled.isEmpty())
    scrollMonths(index().months[60])
    assertFalse(stage.scrolled.isEmpty())
  }

  @Test fun `the menu offers what two fingers do, where there is something to do`() {
    show()
    lateinit var strings: Strings
    assertNull(cardSizeGroup(stage.strings!!, state))
    choose(Grouping.Months)
    strings = stage.strings!!
    val options = idle { cardSizeGroup(strings, state)!!.options }
    assertEquals(listOf("Smaller cards"), options.map { it.label })
    idle { options.single().choose() }
    compose.waitForIdle()
    assertEquals(listOf("Larger cards"), idle { cardSizeGroup(strings, state)!!.options.map { it.label } })
    var on = false
    dayHeadingsOption(strings, on) { on = !on }.let {
      assertEquals("Day headings", it.label)
      it.choose()
    }
    assertTrue(on)
  }

  // ---- cards in a row

  @Test fun `columns are kept for each view`() {
    show()
    choose(Grouping.Months)
    assertTrue(idle { state.canStepColumns(1) })
    assertFalse(idle { state.canStepColumns(-1) })
    idle { state.stepColumns(1) }
    compose.waitForIdle()
    assertEquals(2, state.monthColumns)
    assertEquals(0, state.yearColumns)
    choose(Grouping.Years)
    choose(Grouping.Months)
    assertEquals(2, idle { state.months!!.columns })
  }

  @Test fun `on a tablet lying down years stand three in a row, or two where the owner wants that`() {
    stage.size = DpSize(1280.dp, 800.dp)
    show()
    choose(Grouping.Years)
    assertEquals(3, idle { state.years!!.columns })
    stage.flags = OverviewFlags(yearColumns = 2)
    compose.waitForIdle()
    assertEquals(2, idle { state.years!!.columns })
  }

  @Test fun `each page has its own`() {
    val album = OverviewState()
    show()
    choose(Grouping.Months)
    assertEquals(Grouping.All, album.current)
  }

  @Test fun `back steps up only where the owner wants that`() {
    show()
    choose(Grouping.Years)
    idle { state.stepBack() }
    assertEquals(Grouping.Months, state.current)
    idle { state.stepBack() }
    assertEquals(Grouping.All, state.current)
    idle { state.stepBack() }
    assertEquals(Grouping.All, state.current)
    assertFalse(OverviewFlags().backSteps)
    assertNotEquals(OverviewFlags(), OverviewFlags(backSteps = true))
  }
}
