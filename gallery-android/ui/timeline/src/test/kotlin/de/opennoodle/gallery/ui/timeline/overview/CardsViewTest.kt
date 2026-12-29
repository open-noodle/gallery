package de.opennoodle.gallery.ui.timeline.overview

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Fingers, keys, frames and what a screen reader finds, over a real view with a clock of the test's. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h900dp-420dpi")
class CardsViewTest {
  private lateinit var activity: Activity
  private lateinit var view: CardsView
  private lateinit var canvas: Canvas
  private val fake = FakeCovers(now = { time })
  private var time = 10_000L
  private val haptics = ArrayList<Haptic>()
  private val opened = ArrayList<Int>()
  private val moved = ArrayList<Span>()
  private val scrolls = ArrayList<Float>()
  private val columns = ArrayList<Int>()
  private var place: CardAnchor? = null
  private val index = OverviewIndex.of(months())

  private val listener = object : CardsListener {
    override fun onOpen(position: Int, x: Float, y: Float) { opened += position }
    override fun onMoved(span: Span) { moved += span }
    override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) { if (by != 0f) scrolls += by }
    override fun onColumns(columns: Int) { this@CardsViewTest.columns += columns }
    override fun onPlace(place: CardAnchor?) { this@CardsViewTest.place = place }
  }

  @Before fun setUp() {
    activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
  }

  private fun make(yearly: Boolean = false, index: OverviewIndex? = this.index, anchor: CardAnchor? = null, position: Int = -1, width: Int = WIDTH, height: Int = HEIGHT, rtl: Boolean = false, reduced: Boolean = false, fontScale: Float = 1f) {
    view = CardsView(activity, yearly, fontScale).also { made ->
      made.clock = { time }
      made.listener = listener
      made.play = haptics::add
      made.covers = fake.tiles
      made.words = PlainOverviewWords
      if (rtl) made.layoutDirection = View.LAYOUT_DIRECTION_RTL
      if (reduced) made.policy = MotionPolicy.Reduced
      made.setRoom(80f, 60f, HEAD, FOOT)
      made.submit(index, anchor, position)
    }
    val frame = FrameLayout(activity)
    activity.setContentView(frame)
    frame.addView(view)
    lay(width, height)
    frames(3)
  }

  private fun lay(width: Int = WIDTH, height: Int = HEIGHT) {
    canvas = Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))
    view.layoutParams = FrameLayout.LayoutParams(width, height)
    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
    view.layout(0, 0, width, height)
  }

  private fun frame(ms: Long = 16) {
    time += ms
    shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    view.computeScroll()
    view.draw(canvas)
  }

  private fun frames(count: Int) = repeat(count) { frame() }

  private var downAt = 0L

  private fun touch(action: Int, vararg points: Pair<Float, Float>) {
    if (action == MotionEvent.ACTION_DOWN) downAt = time
    val event = MotionEvent.obtain(
      downAt, time, action, points.size,
      Array(points.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } },
      Array(points.size) { MotionEvent.PointerCoords().apply { x = points[it].first; y = points[it].second; pressure = 1f; size = 1f } },
      0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
    )
    view.dispatchTouchEvent(event)
    event.recycle()
  }

  private fun tap(x: Float, y: Float) {
    touch(MotionEvent.ACTION_DOWN, x to y)
    frame(40)
    touch(MotionEvent.ACTION_UP, x to y)
    frame()
  }

  private fun drag(fromY: Float, toY: Float, x: Float = 400f, steps: Int = 10, hold: Boolean = true) {
    touch(MotionEvent.ACTION_DOWN, x to fromY)
    for (k in 1..steps) {
      frame()
      touch(MotionEvent.ACTION_MOVE, x to fromY + (toY - fromY) * k / steps)
    }
    // Held still at the end: no fling.
    if (hold) repeat(10) { frame(); touch(MotionEvent.ACTION_MOVE, x to toY) }
    touch(MotionEvent.ACTION_UP, x to toY)
    frame()
  }

  private fun pinch(from: Float, to: Float, x: Float = 540f, y: Float = 1200f, steps: Int = 12) {
    touch(MotionEvent.ACTION_DOWN, x to y - from / 2)
    touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), x to y - from / 2, x to y + from / 2)
    for (k in 1..steps) {
      frame()
      val s = from + (to - from) * k / steps
      touch(MotionEvent.ACTION_MOVE, x to y - s / 2, x to y + s / 2)
    }
    touch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), x to y - to / 2, x to y + to / 2)
    touch(MotionEvent.ACTION_UP, x to y - to / 2)
    frame()
  }

  private fun seen(): Card = view.scroll.first()!!

  private fun middleOf(card: Card): Pair<Float, Float> {
    val k = view.scroll.places!!.indexOf(card.key)
    return view.painter.left(k) + card.w / 2 to view.painter.top(k) + card.h / 2
  }

  // ---- fingers

  @Test fun `a tap opens the month of the card at its first photo`() {
    make(position = index.months[20].start)
    val (x, y) = middleOf(seen())
    tap(x, y)
    assertEquals(listOf(index.months[20].start), opened)
    assertEquals(listOf(Haptic.Tick), haptics)
    assertTrue("a tap moves nothing by itself", moved.isEmpty())
  }

  @Test fun `a tap on a year's heading opens nothing`() {
    make()
    val heading = view.scroll.places!!.cards.first()
    tap(300f, heading.y + heading.h / 2)
    assertTrue(opened.isEmpty())
  }

  @Test fun `a tap on a bar opens its month, on the year elsewhere its first`() {
    make(yearly = true)
    val card = view.scroll.places!!.cards[0]
    val step = (card.w - 2 * 22 * DP) / 12
    val bars = card.y + card.h - 40 * DP
    tap(card.x + 22 * DP + step * 2.5f, bars)
    assertEquals(index.months.first { it.year == card.span.year && it.monthOfYear == 2 }.start, opened.single())
    tap(card.x + card.w / 2, card.y + 100 * DP)
    assertEquals(card.span.start, opened.last())
  }

  @Test fun `a bar without photos opens the year`() {
    val sparse = OverviewIndex.of(months(2025, 2020) { _, month -> if (month == 3) 0 else 4 })
    make(yearly = true, index = sparse)
    val card = view.scroll.places!!.cards[0]
    tap(card.x + 22 * DP + (card.w - 2 * 22 * DP) / 12 * 2.5f, card.y + card.h - 40 * DP)
    assertEquals(card.span.start, opened.single())
  }

  @Test fun `mirrored, January's bar is on the right`() {
    make(yearly = true, rtl = true)
    val card = view.scroll.places!!.cards[0]
    val step = (card.w - 2 * 22 * DP) / 12
    tap(WIDTH - (card.x + 22 * DP + step * .5f), card.y + card.h - 40 * DP)
    assertEquals(0, index.months[index.monthAt(opened.single())].monthOfYear)
  }

  @Test fun `a tap in the days panel goes to the nearest day with photos`() {
    val sparse = OverviewIndex.of(listOf(intArrayOf(day(2025, 3, 20), day(2025, 3, 4))))
    make(index = sparse, width = 3600, height = 1600)
    val card = view.scroll.places!!.cards.last()
    // Two photos beside each other end at 920 dp; the days begin after them.
    val start = 2 * 460 * DP
    val step = (card.w - start - 48 * DP) / 31
    tap(card.x + start + 20 * DP + step * 6, card.y + card.h / 2)
    assertEquals(listOf(1), opened)
    tap(card.x + start + 20 * DP + step * 30, card.y + card.h / 2)
    assertEquals(listOf(1, 0), opened)
    tap(card.x + 100, card.y + card.h / 2)
    assertEquals(listOf(1, 0, 0), opened)
    assertEquals(listOf("4 March 2025, 1 photo", "20 March 2025, 1 photo"), node(view.nodes.visible().last()).actionList.filter { it.label != null }.map { it.label })
    // Without the panel the photos fill the card.
    view.flags = OverviewFlags(daysPanel = false)
    frames(3)
    tap(card.x + start + 20 * DP + step * 6, card.y + card.h / 2)
    assertEquals(0, opened.last())
  }

  @Test fun `a drag follows the finger one to one from where it began to mean scrolling`() {
    make()
    val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
    touch(MotionEvent.ACTION_DOWN, 400f to 1500f)
    frame()
    touch(MotionEvent.ACTION_MOVE, 400f to 1500f - slop - 1)
    assertEquals(0f, view.scroll.y, 0f)
    touch(MotionEvent.ACTION_MOVE, 400f to 1500f - slop - 101)
    assertEquals(100f, view.scroll.y, .5f)
    touch(MotionEvent.ACTION_CANCEL, 400f to 1500f)
    assertEquals(100f, view.scroll.y, .5f)
  }

  @Test fun `scrolling tells the dock and the place, and what is read when that changes`() {
    make()
    drag(1800f, 600f)
    assertTrue(scrolls.sum() > 900f)
    assertEquals(seen().span, moved.last())
    assertEquals("once per card", moved.distinct().size, moved.size)
    frames(20)
    assertEquals(view.scroll.anchor(), place)
  }

  @Test fun `a fling goes on and a finger catches it without a tap`() {
    make()
    drag(1900f, 700f, steps = 4, hold = false)
    val before = view.scroll.y
    frames(4)
    assertTrue(view.scroll.y > before)
    touch(MotionEvent.ACTION_DOWN, 400f to 1200f)
    val caught = view.scroll.y
    frame(40)
    touch(MotionEvent.ACTION_UP, 400f to 1200f)
    frames(10)
    assertEquals(caught, view.scroll.y, 0f)
    assertTrue(opened.isEmpty())
  }

  @Test fun `nothing but the user moves what is read`() {
    make(position = index.months[50].start)
    assertEquals(index.months[50], seen().span)
    lay(2400, 1080)
    frames(3)
    view.submit(OverviewIndex.of(months(2026, 2012)))
    frames(3)
    view.chosenColumns = 2
    frames(60)
    view.showPhoto(0)
    frames(3)
    assertTrue(moved.isEmpty())
    assertTrue(scrolls.isEmpty())
  }

  @Test fun `fingers that close in put two months in a row, and it is told once`() {
    make(position = index.months[30].start)
    pinch(900f, 500f)
    assertEquals(2, view.columns)
    assertEquals(listOf(2), columns)
    assertEquals(listOf(Haptic.Tick), haptics)
    frames(120)
    assertTrue(view.isResting)
    assertTrue("a pinch is no tap", opened.isEmpty())
    pinch(400f, 900f)
    assertEquals(1, view.columns)
  }

  @Test fun `the other direction, where the owner wants it so`() {
    make()
    view.flags = OverviewFlags(pinchInForMore = false)
    pinch(400f, 900f)
    assertEquals(2, view.columns)
  }

  @Test fun `a cancelled pinch settles`() {
    make()
    touch(MotionEvent.ACTION_DOWN, 500f to 800f)
    touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 800f, 500f to 1400f)
    frame()
    touch(MotionEvent.ACTION_MOVE, 500f to 830f, 500f to 1370f)
    assertTrue(view.scroll.zoom != 1f)
    touch(MotionEvent.ACTION_CANCEL, 500f to 830f, 500f to 1370f)
    frames(120)
    assertEquals(1f, view.scroll.zoom, 0f)
    assertTrue(view.isResting)
  }

  @Test fun `without two fingers it goes by one`() {
    make()
    assertTrue(view.stepColumns(1))
    assertEquals(listOf(2), columns)
    assertFalse(view.stepColumns(1))
    frames(60)
    assertEquals(2, view.columns)
  }

  @Test fun `covered, nothing is touched and what was begun ends`() {
    make()
    drag(1900f, 700f, steps = 4, hold = false)
    view.hold = true
    val y = view.scroll.y
    frames(10)
    assertEquals(y, view.scroll.y, 0f)
    val (x, at) = middleOf(seen())
    tap(x, at)
    assertTrue(opened.isEmpty())
  }

  // ---- the scrubber

  @Test fun `the scrubber shows itself after a scroll, follows the finger and hides again`() {
    make()
    assertFalse(view.scrubber.isShown)
    drag(1800f, 1200f)
    frames(6)
    assertTrue(view.scrubber.isShown)
    val handle = view.scrubber.handleY
    touch(MotionEvent.ACTION_DOWN, WIDTH - 20f to handle + 30f)
    frame()
    assertEquals("it keeps the place it was taken at", handle, view.scrubber.handleY, .5f)
    assertEquals(Haptic.DragStart, haptics.last())
    val y = view.scroll.y
    touch(MotionEvent.ACTION_MOVE, WIDTH - 20f to handle + 530f)
    frame()
    assertEquals(handle + 500f, view.scrubber.handleY, 1f)
    assertTrue(view.scroll.y > y)
    assertTrue(haptics.last() == Haptic.Tick || haptics.last() == Haptic.FastTick)
    touch(MotionEvent.ACTION_UP, WIDTH - 20f to handle + 530f)
    assertEquals(Haptic.End, haptics.last())
    frame(1300)
    frames(40)
    assertFalse(view.scrubber.isShown)
    assertTrue(opened.isEmpty())
    assertEquals(seen().span, moved.last())
  }

  @Test fun `the ends of the track are the ends of the list`() {
    make()
    drag(1800f, 1200f)
    frames(6)
    touch(MotionEvent.ACTION_DOWN, WIDTH - 20f to view.scrubber.handleY)
    touch(MotionEvent.ACTION_MOVE, WIDTH - 20f to 99_999f)
    assertEquals(view.scroll.most, view.scroll.y, 1f)
    touch(MotionEvent.ACTION_MOVE, WIDTH - 20f to -99_999f)
    assertEquals(0f, view.scroll.y, 1f)
    touch(MotionEvent.ACTION_UP, WIDTH - 20f to 0f)
  }

  @Test fun `the track runs from below the header to above the bar the page leaves room for`() {
    make()
    val dp = 2.625f
    assertTrue("top ${view.scrubber.area.top}", view.scrubber.area.top - 24 * dp >= HEAD)
    assertTrue("bottom ${view.scrubber.area.bottom}", view.scrubber.area.bottom + 24 * dp <= HEIGHT - FOOT)
  }

  @Test fun `the ribbon's colors are where the years are on the track`() {
    fun colorOf(year: Int) = Shades.vivid(0xff000000.toInt() or (year * 7919 and 0xffffff))
    for (yearly in listOf(false, true)) {
      val base = months()
      val colors = IntArray(base.size) { colorOf(java.time.LocalDate.ofEpochDay(base.days[it].toLong()).year) }
      make(yearly = yearly, index = OverviewIndex.of(base.with(2, colors, base.flags)))
      val parts = 150
      val ribbon = view.scrubbed.ribbon(parts)
      val years = view.scrubbed.years()
      assertTrue(years.size > 5)
      for (k in 1 until years.size) {
        val part = (years[k].fraction * parts).toInt()
        if (part + 2 >= parts) continue
        val year = years[k].text.toInt()
        assertEquals("before $year, yearly $yearly", Shades.ribbon(colorOf(year + 1)), ribbon[part - 2])
        assertEquals("after $year, yearly $yearly", Shades.ribbon(colorOf(year)), ribbon[part + 2])
      }
    }
  }

  @Test fun `mirrored, it is on the left`() {
    make(rtl = true)
    drag(1800f, 1200f)
    frames(6)
    assertTrue(view.scrubber.isOnHandle(20f, view.scrubber.handleY))
    assertFalse(view.scrubber.isOnHandle(WIDTH - 20f, view.scrubber.handleY))
  }

  @Test fun `a few months have none`() {
    make(index = OverviewIndex.of(months(2025, 2025) { _, month -> if (month < 4) 3 else 0 }))
    assertFalse(view.scrubber.isUseful)
  }

  @Test fun `back gestures leave the handle alone while it is there`() {
    make()
    assertTrue(view.systemGestureExclusionRects.isEmpty())
    drag(1800f, 1200f)
    frames(3)
    assertEquals(1, view.systemGestureExclusionRects.size)
  }

  // ---- pictures

  @Test fun `covers are asked for as large as they are drawn, and bounded`() {
    make()
    frames(40)
    assertTrue(fake.requested.any { it.second == 720 })
    assertTrue("the small ones of a mosaic are thumbnails", fake.requested.any { it.second <= 320 })
    assertTrue(view.isComplete)
    repeat(40) {
      drag(2000f, 300f, hold = false)
      assertTrue("cards held: ${view.painter.held}", view.painter.held <= 14)
    }
  }

  @Test fun `covers come also when nothing else asks for a frame`() {
    make()
    var frames = 0
    // Only those frames the view itself wants.
    while (frames < 60 && !view.isComplete) {
      view.draw(canvas)
      frames++
      time += 16
    }
    assertTrue(view.isComplete)
    fake.requested.clear()
    val other = FakeCovers(now = { time })
    view.covers = other.tiles
    view.draw(canvas)
    assertFalse("asked for in the first frame", other.requested.isEmpty() && other.asked == 0)
  }

  @Test fun `a cover that comes when nothing moves any more is drawn without a touch, and then nothing is drawn again`() {
    val held = CompletableDeferred<Unit>().also { fake.held = it }
    make(index = OverviewIndex.of(listOf(IntArray(1) { day(2025, 3) })))
    frames(60)
    assertFalse("at rest", view.painter.isAnimating || view.isComplete)
    held.complete(Unit)
    var frames = 0
    // Only those frames the view itself wants.
    do {
      frame()
      frames++
    } while (view.painter.isAnimating && frames < 200)
    assertTrue(view.isComplete)
    assertTrue("$frames frames", frames < 40)
  }

  @Test fun `covered, no covers are asked for`() {
    fake.serving = Serving.Photos
    make(yearly = true)
    frames(40)
    view.hold = true
    fake.requested.clear()
    view.showPhoto(index.years[8].start)
    frames(5)
    assertTrue(fake.requested.isEmpty())
    view.hold = false
    frames(5)
    assertFalse(fake.requested.isEmpty())
  }

  @Test fun `without the server the cards are there in the colors of their photos`() {
    fake.serving = Serving.Failing
    make(position = index.months[7].start)
    frames(10)
    val (x, y) = middleOf(seen())
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(bitmap))
    val count = index.months[7].count
    val pick = index.picks(7, if (count >= 24) 4 else if (count >= 8) 3 else 2)[0]
    val found = bitmap.getPixel((seen().x + 40).toInt(), (y - seen().h / 2 + 40).toInt())
    assertEquals(Integer.toHexString(index.snapshot.colors[pick]), Integer.toHexString(found))
    tap(x, y)
    assertEquals(listOf(index.months[7].start), opened)
  }

  @Test fun `another photo in the place of one shows itself and not what was there`() {
    val one = listOf(IntArray(3) { day(2025, 3) }, keys = longArrayOf(1, 2, 3))
    make(index = OverviewIndex.of(one))
    frames(3)
    view.submit(OverviewIndex.of(listOf(IntArray(3) { day(2025, 3) }, keys = longArrayOf(7, 8, 9))))
    frames(40)
    assertTrue(fake.requested.any { it.first >= 7 })
    assertTrue(view.isComplete)
  }

  @Test fun `a list that changes after the pictures were let go draws none of them`() {
    make()
    frames(40)
    assertTrue(view.isComplete)
    fake.tiles.tiles.clear()
    view.submit(OverviewIndex.of(months(2025, 2012)))
    frames(40)
    assertTrue(view.isComplete)
  }

  @Test fun `layers the system threw away are made again before they are drawn`() {
    make()
    frames(40)
    view.painter.loseLayers()
    assertFalse(view.painter.isMade())
    frame()
    assertTrue(view.painter.isMade())
    assertTrue("the pictures stay", view.isComplete)
  }

  @Test fun `covered for a while its pictures go, and come again`() {
    make()
    frames(40)
    view.hold = true
    frame(5_000)
    assertTrue(fake.tiles.tiles.bytes > 0)
    frame(6_000)
    assertEquals(0L, fake.tiles.tiles.bytes)
    view.hold = false
    frames(40)
    assertTrue(view.isComplete)
    view.hold = true
    frame(2_000)
    view.hold = false
    frame(20_000)
    assertTrue("shown again in time, they stay", fake.tiles.tiles.bytes > 0)
  }

  @Test fun `out of sight nothing is held`() {
    make()
    assertTrue(view.painter.held > 0)
    (view.parent as FrameLayout).removeView(view)
    assertEquals(0, view.painter.held)
  }

  @Test fun `nothing known is a skeleton, nothing there is nothing`() {
    make(index = null)
    assertTrue(view.isLoading)
    tap(400f, 1200f)
    assertTrue(opened.isEmpty())
    view.submit(OverviewIndex.of(listOf(IntArray(0))))
    frames(3)
    tap(400f, 1200f)
    assertTrue(opened.isEmpty())
    view.submit(index)
    frames(3)
    assertEquals(0f, view.scroll.y, 0f)
  }

  // ---- coming back

  @Test fun `it opens where it was left, above a photo that says otherwise`() {
    make(anchor = CardAnchor(index.months[33].month, -50f), position = index.months[3].start)
    assertEquals(CardAnchor(index.months[33].month, -50f), view.scroll.anchor())
  }

  @Test fun `turned and turned back it is where it was`() {
    make(position = index.months[33].start)
    drag(1500f, 1400f)
    val before = view.scroll.anchor()
    lay(2400, 1080)
    frames(2)
    lay()
    frames(2)
    assertEquals(before!!.key, view.scroll.anchor()!!.key)
    assertEquals(before.offset, view.scroll.anchor()!!.offset, 1f)
  }

  // ---- motion

  @Test fun `bars grow once and then nothing is drawn again`() {
    make(yearly = true)
    frames(120)
    assertFalse(view.painter.isAnimating)
  }

  @Test fun `reduced, columns change at once and nothing gives`() {
    make(reduced = true)
    view.stepColumns(1)
    frame()
    assertFalse(view.scroll.isMoving)
  }

  @Test fun `scrolling to the top is the user's`() {
    make(position = index.months[90].start)
    view.scrollToTop()
    frames(60)
    assertEquals(0f, view.scroll.y, 0f)
    assertEquals(index.months[0], moved.last())
  }

  // ---- keys and screen readers

  private fun key(code: Int, meta: Int = 0) = view.onKeyDown(code, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))

  @Test fun `keys scroll by pages, to the ends, and change the columns`() {
    make()
    assertTrue(key(KeyEvent.KEYCODE_PAGE_DOWN))
    frames(30)
    assertTrue(view.scroll.y > 1000f)
    assertTrue(key(KeyEvent.KEYCODE_MOVE_END))
    assertEquals(view.scroll.most, view.scroll.y, 0f)
    assertTrue(key(KeyEvent.KEYCODE_MOVE_HOME))
    assertEquals(0f, view.scroll.y, 0f)
    assertTrue(key(KeyEvent.KEYCODE_MINUS))
    assertEquals(2, view.columns)
    assertTrue(key(KeyEvent.KEYCODE_PLUS))
    assertEquals(1, view.columns)
  }

  @Test fun `a wheel scrolls, with control it changes the columns`() {
    make()
    fun wheel(by: Float, meta: Int = 0) {
      val event = MotionEvent.obtain(
        time, time, MotionEvent.ACTION_SCROLL, 1, arrayOf(MotionEvent.PointerProperties()),
        arrayOf(MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_VSCROLL, by) }), meta, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
      )
      view.onGenericMotionEvent(event)
    }
    wheel(-3f)
    assertTrue(view.scroll.y > 0f)
    wheel(-1f, KeyEvent.META_CTRL_ON)
    assertEquals(2, view.columns)
  }

  private fun node(id: Int): AccessibilityNodeInfo = view.accessibilityNodeProvider.createAccessibilityNodeInfo(id)!!

  @Test fun `a screen reader finds the cards that can be seen, as buttons that say what they open`() {
    make()
    val nodes = view.nodes.visible().map(::node)
    assertEquals("Position in time", nodes[0].contentDescription)
    assertTrue(nodes[1].isHeading)
    assertEquals("2025, ${index.years[0].count} photos", nodes[1].contentDescription)
    assertEquals("December 2025, ${index.months[0].count} photos, show days", nodes[2].contentDescription)
    assertEquals("android.widget.Button", nodes[2].className)
    assertTrue(nodes[2].isClickable)
    nodes[2].let { assertTrue(view.accessibilityNodeProvider.performAction(view.nodes.visible()[2], AccessibilityNodeInfo.ACTION_CLICK, null)) }
    assertEquals(listOf(0), opened)
  }

  @Test fun `what the header covers is not read first`() {
    make(position = index.months[20].start)
    assertTrue(node(view.nodes.visible()[1]).contentDescription.startsWith(PlainOverviewWords.monthAndYear(index.months[20])))
  }

  @Test fun `every bar of a year is an action of its card`() {
    make(yearly = true)
    val id = view.nodes.visible().first { node(it).className == "android.widget.Button" }
    val actions = node(id).actionList.filter { it.label != null }
    assertEquals(12, actions.size)
    assertEquals("January 2025, ${index.months[11].count} photos", actions[0].label)
    assertTrue(view.accessibilityNodeProvider.performAction(id, actions[2].id, null))
    assertEquals(listOf(index.months[9].start), opened)
  }

  @Test fun `the scrubber is something to adjust, month by month`() {
    make()
    assertTrue(view.accessibilityNodeProvider.performAction(CardNodes.SCRUBBER, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
    assertEquals(index.months[1], seen().span)
    assertEquals("November 2025", node(CardNodes.SCRUBBER).stateDescription)
    assertTrue(view.accessibilityNodeProvider.performAction(CardNodes.SCRUBBER, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
    assertEquals(index.months[0], seen().span)
    val arguments = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 100f) }
    assertTrue(view.accessibilityNodeProvider.performAction(CardNodes.SCRUBBER, android.R.id.accessibilityActionSetProgress, arguments))
    assertEquals(view.scroll.most, view.scroll.y, 1f)
    assertEquals(seen().span, moved.last())
  }

  @Test fun `what is focused stays the same card when photos come in above`() {
    make(position = index.months[20].start)
    val id = view.nodes.visible().first { node(it).contentDescription?.startsWith(PlainOverviewWords.monthAndYear(index.months[20])) == true }
    view.submit(OverviewIndex.of(months(2026, 2012)))
    frames(3)
    assertTrue(node(id).contentDescription.startsWith(PlainOverviewWords.monthAndYear(index.months[20])))
    assertTrue(id in view.nodes.visible())
  }

  @Test fun `the list is a collection that scrolls`() {
    make()
    val host = view.createAccessibilityNodeInfo()
    assertTrue(host.isScrollable)
    assertEquals(index.months.size, host.collectionInfo.rowCount)
    assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
    frames(30)
    assertTrue(view.scroll.y > 0f)
  }

  @Test fun `nothing is found where nothing is`() {
    make(index = OverviewIndex.of(listOf(IntArray(0))))
    assertTrue(view.nodes.visible().isEmpty())
    assertNull(view.scroll.first())
    assertTrue(abs(view.scroll.y) == 0f)
  }

  private companion object {
    const val WIDTH = 1080
    const val HEIGHT = 2400
    const val HEAD = 300f
    const val FOOT = 375f
    const val DP = 2.625f
  }
}
