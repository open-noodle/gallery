package de.opennoodle.gallery.ui.timeline

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.FrameLayout
import androidx.customview.widget.ExploreByTouchHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.RowSuccessors
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.image.TileTier
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Fingers, keys, frames and what a screen reader finds, over a real view with a clock of the test's. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h900dp-420dpi")
class TimelineViewTest {
  private lateinit var activity: Activity
  private lateinit var frame: FrameLayout
  private lateinit var view: TimelineView
  private lateinit var canvas: Canvas
  private val fake = FakePictures(now = { time })
  private var time = 10_000L
  private val haptics = ArrayList<Haptic>()
  private val selection = RowSelection()

  private val opened = ArrayList<Int>()
  private val levels = ArrayList<Int>()
  private val scrolls = ArrayList<Float>()
  private val edges = ArrayList<Float>()
  private var range = 0..0
  private val listener = object : GridListener {
    override fun onOpen(position: Int) { opened += position }
    override fun onLevel(level: Int) { levels += level }
    override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) { if (by != 0f) scrolls += by }
    override fun onRange(first: Int, last: Int) { range = first..last }
    override fun onEdge(edge: Float) { edges += edge }
  }

  @Before fun setUp() {
    activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    frame = FrameLayout(activity)
    view = make()
    activity.setContentView(frame)
    shadowOf(Looper.getMainLooper()).idle()
    // From here on frames are the test's: one that asks for the next would be drawn for ever.
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
    canvas = Canvas(Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888))
    lay()
  }

  private fun make() = TimelineView(activity).also { made ->
    frame.removeAllViews()
    made.clock = { time }
    made.listener = listener
    made.play = haptics::add
    made.pictures = fake.pictures
    made.words = PlainGridWords
    made.selection = selection
    made.setRoom(80f, 60f, 220f, 315f)
    frame.addView(made, FrameLayout.LayoutParams(WIDTH, HEIGHT))
  }

  private fun lay(width: Int = WIDTH, height: Int = HEIGHT) {
    frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
    view.layoutParams = FrameLayout.LayoutParams(width, height)
    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
    view.layout(0, 0, width, height)
  }

  private fun frames(count: Int = 1) = repeat(count) {
    time += 16
    view.computeScroll()
    view.draw(canvas)
    // Long enough for the window's own frame, which holds up what was posted.
    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
  }

  private fun show(snapshot: IndexSnapshot = photos(20_000), level: Int = Levels.START) {
    view.snapTo(level)
    view.submit(snapshot)
    frames(3)
  }

  private fun touch(action: Int, x: Float, y: Float, buttons: Int = 0, source: Int = InputDevice.SOURCE_TOUCHSCREEN) {
    val event = MotionEvent.obtain(time, time, action, x, y, 1f, 1f, 0, 1f, 1f, 0, 0)
    event.source = source
    if (buttons != 0) event.let { e ->
      val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
      val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y }
      val mouse = MotionEvent.obtain(time, time, action, 1, arrayOf(properties), arrayOf(coords), 0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
      view.onTouchEvent(mouse)
      e.recycle()
      return
    }
    view.onTouchEvent(event)
    event.recycle()
  }

  private fun two(action: Int, a: Pair<Float, Float>, b: Pair<Float, Float>) {
    val properties = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
    val coords = arrayOf(a, b).map { (x, y) -> MotionEvent.PointerCoords().apply { this.x = x; this.y = y } }.toTypedArray()
    val event = MotionEvent.obtain(time, time, action, 2, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    view.onTouchEvent(event)
    event.recycle()
  }

  private fun middle(position: Int): Pair<Float, Float> {
    val layout = view.model.layout()
    return layout.left(position) + layout.cell / 2 to (layout.top(position) - view.model.scroll).toFloat() + layout.cellHeight(position) / 2
  }

  private fun tap(position: Int) {
    val (x, y) = middle(position)
    touch(MotionEvent.ACTION_DOWN, x, y)
    frames(2)
    touch(MotionEvent.ACTION_UP, x, y)
    frames()
  }

  private fun hold() = shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)

  private fun drag(fromY: Float, toY: Float, steps: Int = 10, x: Float = 400f) {
    touch(MotionEvent.ACTION_DOWN, x, fromY)
    for (k in 1..steps) {
      frames()
      touch(MotionEvent.ACTION_MOVE, x, fromY + (toY - fromY) * k / steps)
    }
  }

  // ---- one finger

  @Test fun `a tap opens the photo under it, and only that`() {
    show()
    tap(9)
    assertEquals(listOf(9), opened)
    assertEquals(0, selection.size)
  }

  @Test fun `at the densest level a tap zooms to fifteen a row where it lands, and there to three a row`() {
    show(level = Levels.last)
    tap(view.model.layout().at(300f, view.model.scroll + 1200, false))
    frames(60)
    assertEquals(Levels.last - 1, view.model.settled)
    tap(view.model.layout().at(300f, view.model.scroll + 1200, false))
    frames(80)
    assertEquals(1, view.model.settled)
    assertTrue("photos that small do not open", opened.isEmpty())
    assertEquals(listOf(Levels.last - 1, 1), levels)
    // One for each tap, and one for each level on the way.
    assertEquals(2 + 5, haptics.count { it == Haptic.Tick })
  }

  @Test fun `the tap zooms in around where it lands`() {
    show(level = Levels.last - 1)
    val layout = view.model.layout()
    val photo = layout.at(50f, view.model.scroll + 1200, false)
    tap(photo)
    frames(80)
    assertEquals(1, view.model.settled)
    assertEquals("the left three of fifteen", 0, view.model.layout().visual(photo))
  }

  @Test fun `while selecting a tap at the densest level still selects, and further in a tap opens`() {
    show(level = Levels.last)
    val (x, y) = middle(40)
    touch(MotionEvent.ACTION_DOWN, x, y)
    hold()
    touch(MotionEvent.ACTION_UP, x, y)
    // Held this far out, a hold takes the photos around it too.
    val held = selection.size
    assertTrue(held > 0)
    tap(80)
    frames(60)
    assertEquals(1, abs(selection.size - held))
    assertEquals(Levels.last, view.model.settled)
    assertTrue(opened.isEmpty())
    selection.clear()
    show(level = Levels.last - 2)
    tap(9)
    assertEquals(listOf(9), opened)
  }

  @Test fun `a drag scrolls from the slop crossing without a jump and follows the finger`() {
    show()
    drag(1500f, 900f, 12)
    val moved = view.model.scroll
    assertTrue("$moved", moved in 480.0..600.0)
    touch(MotionEvent.ACTION_MOVE, 400f, 880f)
    assertEquals(moved + 20, view.model.scroll, .5)
    touch(MotionEvent.ACTION_UP, 400f, 880f)
    assertTrue(opened.isEmpty())
    assertTrue(scrolls.isNotEmpty())
  }

  @Test fun `a tap that stops a fling opens nothing`() {
    show()
    drag(1800f, 600f, 3)
    touch(MotionEvent.ACTION_UP, 400f, 600f)
    assertFalse(view.isResting)
    touch(MotionEvent.ACTION_DOWN, 400f, 1000f)
    touch(MotionEvent.ACTION_UP, 400f, 1000f)
    assertTrue(opened.isEmpty())
  }

  @Test fun `holding selects, and dragging on selects a range that can shrink again`() {
    show()
    val (x, y) = middle(5)
    touch(MotionEvent.ACTION_DOWN, x, y)
    hold()
    assertEquals(1, selection.size)
    assertTrue(Haptic.LongPress in haptics)
    val (x2, y2) = middle(14)
    touch(MotionEvent.ACTION_MOVE, x2, y2)
    assertEquals(10, selection.size)
    val (x3, y3) = middle(8)
    touch(MotionEvent.ACTION_MOVE, x3, y3)
    assertEquals(4, selection.size)
    touch(MotionEvent.ACTION_UP, x3, y3)
    assertTrue(opened.isEmpty())
    tap(5)
    assertEquals("a tap goes on selecting", 3, selection.size)
  }

  @Test fun `a drag keeps what was selected before it`() {
    show()
    selection.set(view.model.snapshot!!, 20, 22, true)
    val (x, y) = middle(5)
    touch(MotionEvent.ACTION_DOWN, x, y)
    hold()
    middle(7).let { touch(MotionEvent.ACTION_MOVE, it.first, it.second) }
    middle(5).let { touch(MotionEvent.ACTION_MOVE, it.first, it.second) }
    assertEquals(3, selection.size)
    touch(MotionEvent.ACTION_UP, x, y)
  }

  @Test fun `read-only neither selects by holding nor by a chip`() {
    show()
    view.isSelectable = false
    val (x, y) = middle(5)
    touch(MotionEvent.ACTION_DOWN, x, y)
    hold()
    assertEquals(0, selection.size)
    touch(MotionEvent.ACTION_UP, x, y)
  }

  @Test fun `holding the chip of a month selects the month, whatever is on screen of it`() {
    show(level = 3)
    val chip = view.painter.chips(view.model.layout(), view.model.snapshot!!).first { view.painter.chipMiddle(view.model.layout(), it) > 400 }
    view.model.scrollTo(view.model.scroll + view.painter.chipMiddle(view.model.layout(), chip) - 1000)
    frames()
    touch(MotionEvent.ACTION_DOWN, view.painter.chipLeft(chip) + 20, view.painter.chipMiddle(view.model.layout(), chip))
    hold()
    val layout = view.model.layout()
    assertEquals(layout.markEnd(chip.mark) - layout.marks[chip.mark], selection.size)
    touch(MotionEvent.ACTION_UP, 0f, 0f)
  }

  /** Months (or years) of [sizes] photos each, newest first, all on the 1st, from 2026-04 back. */
  private fun months(vararg sizes: Int, year: Boolean = false): IndexSnapshot {
    val days = ArrayList<Int>()
    sizes.forEachIndexed { m, size ->
      val start = if (year) java.time.LocalDate.of(2026 - m, 4, 1) else java.time.LocalDate.of(2026, 4, 1).minusMonths(m.toLong())
      repeat(size) { days += start.toEpochDay().toInt() }
    }
    return snapshotOf(LongArray(days.size) { days.size - it.toLong() }) { days[it] }
  }

  private fun chipDays(): List<Pair<Int, java.time.LocalDate>> {
    val layout = view.model.layout()
    val snapshot = view.model.snapshot!!
    return view.painter.chips(layout, snapshot).map { it.row to java.time.LocalDate.ofEpochDay(snapshot.days[layout.marks[it.mark]].toLong()) }
  }

  @Test fun `a row where several months start is named after the first of them, the photo it is read from`() {
    // Seven a row at level 3: row 0 is all of April and three of March; row 1 the rest of March, then February, January and December.
    show(months(4, 6, 1, 1, 30), level = 3)
    assertEquals(7, view.model.layout().cols)
    assertEquals(listOf(0 to java.time.LocalDate.of(2026, 4, 1), 1 to java.time.LocalDate.of(2026, 2, 1)), chipDays())
  }

  @Test fun `a small set has the chip of its first photo's month, not of the last month in the row`() {
    // A person found in five photos of five months: one row, read from the newest.
    show(months(1, 1, 1, 1, 1), level = 3)
    assertEquals(listOf(0 to java.time.LocalDate.of(2026, 4, 1)), chipDays())
  }

  @Test fun `year chips too name the first year that starts in the row`() {
    show(months(2, 3, 1, 200, year = true), level = 5)
    assertEquals(0 to java.time.LocalDate.of(2026, 4, 1), chipDays().first())
  }

  private val dp get() = view.resources.displayMetrics.density

  /** 8 dp below where the photos begin: 80 of the system's bar and 220 of the header. */
  private val chipLine get() = 300f + 8 * dp

  /** At [level], a month (or year) with room after it: its chip stands well above the line, the next one far below. */
  private fun underTheLine(level: Int): Int {
    show(level = level)
    val layout = view.model.layout()
    val chips = view.painter.chips(layout, view.model.snapshot!!)
    val k = (chips.size / 3 until chips.size - 1).first { chips[it + 1].row - chips[it].row >= 12 }
    val top = view.painter.chipMiddle(layout, chips[k]) - view.painter.chipHeight / 2
    view.model.scrollTo(view.model.scroll + top - chipLine + 2 * layout.pitch)
    frames()
    return k
  }

  @Test fun `the chip of what goes by stays under the header until the next one pushes it up and it fades`() {
    for (level in listOf(3, 5)) {
      val k = underTheLine(level)
      val layout = view.model.layout()
      val chips = view.painter.chips(layout, view.model.snapshot!!)
      val high = view.painter.chipHeight
      fun natural(i: Int) = view.painter.chipMiddle(layout, chips[i]) - high / 2
      fun top(i: Int) = view.painter.chipMiddle(layout, chips, i) - high / 2
      assertTrue("its own place is above", natural(k) < chipLine - layout.pitch)
      assertEquals(chipLine, top(k), .5f)
      assertEquals(1f, view.painter.chipAlpha(layout, chips, k), 0f)
      assertEquals("the one before has gone", 0f, view.painter.chipAlpha(layout, chips, k - 1), 0f)
      assertEquals("the next one is where it is", natural(k + 1), top(k + 1), 0f)
      // The next one comes half a chip into it.
      view.model.scrollTo(view.model.scroll + natural(k + 1) - (chipLine + high + 6 * dp) + high / 2)
      frames()
      assertEquals(natural(k + 1) - high - 6 * dp, top(k), .5f)
      assertEquals(.5f, view.painter.chipAlpha(layout, chips, k), .02f)
      // And back.
      view.model.scrollTo(0.0)
      frames()
      assertEquals(natural(k), top(k), 0f)
    }
  }

  @Test fun `holding a chip where it stands under the header selects its month`() {
    val k = underTheLine(3)
    val layout = view.model.layout()
    val chip = view.painter.chips(layout, view.model.snapshot!!)[k]
    touch(MotionEvent.ACTION_DOWN, view.painter.chipLeft(chip) + 20, chipLine + view.painter.chipHeight / 2)
    hold()
    assertEquals(layout.markEnd(chip.mark) - layout.marks[chip.mark], selection.size)
    touch(MotionEvent.ACTION_UP, 0f, 0f)
  }

  private fun pixel(y: Float): Int {
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(bitmap))
    return bitmap.getPixel(WIDTH / 2 + 7, y.toInt())
  }

  /** Draws only the frames that are asked for, as a screen does, and gives how many. */
  private fun framesAskedFor(on: Canvas): Int {
    var count = 0
    do {
      time += 16
      view.draw(on)
      count++
    } while (view.painter.isAnimating && count < 200)
    return count
  }

  /** As a person's page opens: the photos are known before the grid is laid out. */
  @Test fun `a photo that comes when nothing moves any more is drawn without a touch, and then nothing is drawn again`() {
    val held = CompletableDeferred<Unit>().also { fake.held = it }
    val screen = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    view = make()
    view.submit(photos(1), wave = true, fit = true)
    lay()
    framesAskedFor(Canvas(screen))
    assertFalse("at rest", view.painter.isAnimating)
    assertEquals("it is on its way", listOf(1L), fake.requested)
    held.complete(Unit)
    val frames = framesAskedFor(Canvas(screen))
    val (x, y) = middle(0)
    near(photo(1, 8).getPixel(4, 1), screen.getPixel(x.toInt(), y.toInt()), "the photo")
    assertTrue("$frames frames: it fades in and that is all", frames < 20)
  }

  private fun darkened(color: Int, by: Float) =
    android.graphics.Color.rgb((Color.red(color) * (1 - by)).toInt(), (Color.green(color) * (1 - by)).toInt(), (Color.blue(color) * (1 - by)).toInt())

  private fun near(expected: Int, actual: Int, what: String) =
    assertTrue("$what: ${Integer.toHexString(expected)} / ${Integer.toHexString(actual)}", listOf(Color::red, Color::green, Color::blue).all { abs(it(expected) - it(actual)) <= 6 })

  @Test fun `scrolled, the photos under the title darken, fading in over 240 ms and out again at the top`() {
    show()
    view.model.scrollTo(900.0)
    frames(40)
    // Under the system's bar, where full strength ends with the header's row (24 dp above where the photos begin at 80 + 220), and
    // below the band, which ends 4 dp above them.
    val ys = listOf(2f, 300 - 24 * dp - 2, 300 - 4 * dp + 4)
    val plain = ys.map(::pixel)
    view.seeThroughTop = true
    frames(1)
    assertTrue("fades in", Color.red(pixel(2f)) > Color.red(darkened(plain[0], SeeThroughTop.TOP)) + 10 || Color.green(pixel(2f)) > Color.green(darkened(plain[0], SeeThroughTop.TOP)) + 10)
    frames(20)
    near(darkened(plain[0], SeeThroughTop.TOP), pixel(ys[0]), "top")
    near(darkened(plain[1], SeeThroughTop.EDGE), pixel(ys[1]), "full strength ends")
    assertEquals("nothing below the band", plain[2], pixel(ys[2]))
    view.model.scrollTo(0.0)
    frames(1)
    val atTop = pixel(2f)
    frames(20)
    view.seeThroughTop = false
    assertEquals("gone at the top", pixel(2f), run { view.seeThroughTop = true; pixel(2f) })
    assertTrue(atTop != 0)
  }

  @Test fun `without being asked the top stays as it is`() {
    show()
    view.model.scrollTo(900.0)
    frames(40)
    val plain = pixel(2f)
    frames(20)
    assertEquals(plain, pixel(2f))
  }

  @Test fun `holding a heading selects its day, and again takes it back`() {
    view.setStyle(GridStyle(dayHeadings = true))
    show()
    val layout = view.model.layout()
    val y = (layout.tops[1] + layout.header * .6 - view.model.scroll).toFloat()
    touch(MotionEvent.ACTION_DOWN, 60f, y)
    hold()
    assertEquals(layout.end(1) - layout.starts[1], selection.size)
    touch(MotionEvent.ACTION_UP, 60f, y)
    touch(MotionEvent.ACTION_DOWN, 60f, y)
    touch(MotionEvent.ACTION_UP, 60f, y)
    assertEquals(0, selection.size)
  }

  @Test fun `a drag at the edge scrolls on`() {
    show()
    val (x, y) = middle(9)
    touch(MotionEvent.ACTION_DOWN, x, y)
    hold()
    touch(MotionEvent.ACTION_MOVE, x, HEIGHT - 20f)
    val before = selection.size
    frames(25)
    assertTrue("${view.model.scroll}", view.model.scroll > 300)
    assertTrue(selection.size > before)
    touch(MotionEvent.ACTION_UP, x, HEIGHT - 20f)
    val at = view.model.scroll
    frames(25)
    assertEquals(at, view.model.scroll, 0.0)
  }

  // ---- two fingers

  @Test fun `two fingers zoom, and letting go settles at a level that is told once`() {
    show()
    two(MotionEvent.ACTION_DOWN, 500f to 900f, 500f to 900f)
    two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 700f, 500f to 1700f)
    for (k in 1..30) {
      frames()
      two(MotionEvent.ACTION_MOVE, 500f to 700f + k * 7, 500f to 1700f - k * 7)
    }
    assertTrue(view.model.isZooming)
    frames(10)
    two(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 910f, 500f to 1490f)
    touch(MotionEvent.ACTION_UP, 500f, 940f)
    frames(120)
    assertFalse(view.model.isZooming)
    assertEquals(listOf(3), levels)
    assertEquals(1, haptics.count { it == Haptic.Tick })
    assertTrue("two fingers are never a tap", opened.isEmpty())
    assertEquals(0, selection.size)
  }

  @Test fun `a second finger ends a hold`() {
    show()
    val (x, y) = middle(5)
    touch(MotionEvent.ACTION_DOWN, x, y)
    two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), x to y, x to y + 600)
    hold()
    assertEquals(0, selection.size)
  }

  @Test fun `with reduced motion a zoom from the menu is there at once`() {
    view.policy = MotionPolicy.Reduced
    show()
    view.zoomOut()
    assertEquals(3, view.model.settled)
    assertEquals(listOf(3), levels)
  }

  // ---- the list changes

  private fun plus(list: IndexSnapshot, vararg keys: Long, flags: Int = 32) = snapshotOf(
    keys + LongArray(list.size) { list.keyLow(it) }, IntArray(keys.size + list.size) { if (it < keys.size) flags else list.flags[it - keys.size] },
  ) { if (it < keys.size) list.days[0] else list.days[it - keys.size] }

  @Test fun `a changed list keeps the place, the selection and the open photo's cell`() {
    val list = photos(20_000)
    show(list)
    view.jumpTo(5000)
    frames(3)
    val row = list.key(5010)
    val before = view.rectOf(row)!!
    selection.add(row)
    view.hidden = row
    view.submit(plus(list, 900_001, 900_002, 900_003))
    frames(60)
    val after = view.rectOf(row)!!
    assertEquals(before.left, after.left, 1f)
    assertEquals(before.top, after.top, 1f)
    assertTrue(row in selection.keys)
  }

  @Test fun `a list that changes under two fingers waits until they have let go`() {
    val list = photos(20_000)
    show(list)
    view.jumpTo(5000)
    frames(2)
    two(MotionEvent.ACTION_DOWN, 500f to 900f, 500f to 900f)
    two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 700f, 500f to 1700f)
    for (k in 1..20) {
      frames()
      two(MotionEvent.ACTION_MOVE, 500f to 700f + k * 7, 500f to 1700f - k * 7)
      if (k == 10) view.submit(plus(list, 900_001))
    }
    assertTrue(view.model.isZooming)
    assertEquals(20_000, view.model.size)
    two(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 840f, 500f to 1560f)
    touch(MotionEvent.ACTION_UP, 500f, 840f)
    var zooming = 0
    while (view.model.isZooming && zooming++ < 120) frames()
    assertFalse(view.model.isZooming)
    frames(10)
    assertEquals("and until the pictures of the level have come", 20_000, view.model.size)
    view.submit(plus(list, 900_001, 900_002))
    frames(20)
    assertEquals(20_002, view.model.size)
  }

  @Test fun `a list that waits is not lost when the page goes`() {
    val list = photos(20_000)
    show(list)
    view.zoomIn()
    frames(3)
    view.submit(plus(list, 900_001))
    assertEquals(20_000, view.model.size)
    (view.parent as FrameLayout).removeView(view)
    assertEquals(20_001, view.model.size)
  }

  @Test fun `a fling goes on when the list changes under it`() {
    val list = photos(20_000)
    show(list)
    drag(1800f, 600f, 3)
    touch(MotionEvent.ACTION_UP, 400f, 600f)
    frames(3)
    assertFalse(view.isResting)
    view.submit(plus(list, 900_001))
    assertFalse("it stopped", view.isResting)
    val at = view.model.scroll
    frames(5)
    assertTrue(view.model.scroll > at + 50)
  }

  @Test fun `photos that only come at the end move nothing, also in a fling`() {
    // A search reads its answer page by page: each page came as a changed list, whose move to the same places held the photos where
    // they had been on the screen while the fling went on, and let them go (seen filtered by a person).
    val list = photos(20_000)
    show(list)
    drag(1800f, 600f, 3)
    touch(MotionEvent.ACTION_UP, 400f, 600f)
    frames(3)
    assertFalse(view.isResting)
    val more = snapshotOf(LongArray(list.size + 300) { if (it < list.size) list.keyLow(it) else 900_000L + it }) {
      list.days[minOf(it, list.size - 1)]
    }
    var at = view.model.scroll
    view.submit(more)
    assertEquals(20_300, view.model.size)
    assertFalse("it moved photos that stayed", view.painter.isReflowing)
    assertFalse("it stopped", view.isResting)
    repeat(5) {
      frames()
      assertFalse("it moved photos that stayed", view.painter.isReflowing)
      assertTrue("it went back", view.model.scroll >= at)
      at = view.model.scroll
    }
  }

  @Test fun `photos that stay go on with a fling while others take the places of stand-ins`() {
    // A browse search reads its months as the grid reaches them: each one read moved every photo from where it had been on the
    // screen, so in a fling the photos that stayed were held back and let go (seen filtered by a person).
    val list = photos(20_000)
    show(list)
    view.jumpTo(5000)
    frames(2)
    drag(1800f, 600f, 3)
    touch(MotionEvent.ACTION_UP, 400f, 600f)
    frames(3)
    assertFalse(view.isResting)
    val layout = view.model.layout()
    val stays = layout.at(10f, view.model.scroll + 900, false)
    val read = (stays + layout.cols * 30) until (stays + layout.cols * 30 + 300)
    view.submit(snapshotOf(LongArray(list.size) { if (it in read) 900_000L + it else list.keyLow(it) }) { list.days[it] })
    assertTrue(view.painter.isReflowing)
    val at = view.model.scroll
    repeat(6) { k ->
      frames()
      val y = (view.model.layout().top(stays) - view.model.scroll).toFloat()
      assertEquals("frame $k", y, view.painter.drawnTop(stays), 1f)
    }
    assertTrue("it stopped", view.model.scroll > at + 50)
  }

  @Test fun `a drag that selects goes on from its photo when the list changes under it`() {
    val list = photos(20_000)
    show(list)
    view.jumpTo(5000)
    frames(2)
    val (x, y) = middle(5012)
    touch(MotionEvent.ACTION_DOWN, x, y)
    hold()
    view.submit(plus(list, 900_001, 900_002))
    frames(2)
    middle(5012 + 2 + 3).let { touch(MotionEvent.ACTION_MOVE, it.first, it.second) }
    assertEquals((5012..5015).map { list.key(it) }.toSet(), selection.keys.toSet())
    touch(MotionEvent.ACTION_UP, x, y)
  }

  @Test fun `an unchanged order is only drawn anew`() {
    val list = photos(2000)
    show(list)
    val layout = view.model.layout()
    view.submit(list.with(2, list.colors, IntArray(list.size) { TileFlags.FAVORITE or 32 }))
    assertTrue(view.model.layout() === layout)
  }

  @Test fun `another list starts at the top, the first one with its anchor`() {
    show()
    view.jumpTo(5000)
    val anchor = view.model.anchor()!!
    val y = view.rectOf(5000)!!.top
    view.submit(photos(3000, seed = 9), afresh = true)
    assertEquals(0.0, view.model.scroll, 0.0)
    view = make()
    view.submit(photos(20_000), anchor)
    lay()
    frames()
    assertEquals(y, view.rectOf(5000)!!.top, 1f)
  }

  @Test fun `it is a skeleton until it is known, then empty or not`() {
    assertTrue(view.isLoading)
    frames()
    view.submit(snapshotOf(LongArray(0)) { 0 })
    assertFalse(view.isLoading)
    frames()
    assertFalse(view.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5f, 5f, 0)))
    view.submit(photos(10))
    frames(3)
    assertEquals(0..9, range)
  }

  @Test fun `the edge of what is above the photos follows the scroll`() {
    show()
    drag(1500f, 1000f)
    assertEquals(view.model.headEnd, edges.last(), .5f)
    touch(MotionEvent.ACTION_UP, 400f, 1000f)
  }

  @Test fun `turning the window keeps the photo`() {
    show()
    view.jumpTo(7000)
    frames(2)
    val third = view.model.layout().at(0f, view.model.scroll + HEIGHT / 3.0, false)
    lay(HEIGHT, WIDTH)
    val y = view.model.layout().top(third) - view.model.scroll
    assertTrue("$y", y in -400.0..800.0)
  }

  @Test fun `where a photo is, and revealing one that is not`() {
    show()
    val list = view.model.snapshot!!
    assertNotNull(view.rectOf(list.key(3)))
    assertNull(view.rectOf(list.key(9000)))
    assertTrue(view.reveal(list.key(9000)))
    assertNotNull(view.rectOf(list.key(9000)))
    assertFalse(view.reveal(RowKey(0, -5)))
  }

  @Test fun `the top comes back in a short movement, from anywhere`() {
    show()
    view.jumpTo(15_000)
    frames(2)
    view.scrollToTop()
    frames(60)
    assertEquals(0.0, view.model.scroll, 0.0)
  }

  // ---- always something to see

  /** Cells in the middle of the screen with nothing but the page's own color. */
  private fun blank(): Int {
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(android.graphics.Color.MAGENTA)
    view.draw(Canvas(bitmap))
    val layout = view.model.layout()
    var blank = 0
    for (position in layout.at(0f, view.model.scroll + 500, false)..layout.at(WIDTH - 1f, view.model.scroll + 1300, false)) {
      val x = layout.left(position) + layout.cell / 2
      val y = layout.top(position) - view.model.scroll + layout.cell / 2
      val color = bitmap.getPixel(x.toInt(), y.toInt())
      if (color == android.graphics.Color.MAGENTA || color == view.colors.surface) blank++
    }
    return blank
  }

  @Test fun `at every level and however fast, no cell is ever without a color`() {
    // Most photos take for ever, some are there at once: pages are shown before they are whole.
    fake.arrives = { it % 7 == 0L }
    view.isSmoothScrubbing = true
    show()
    for (level in 0..Levels.last) {
      view.snapTo(level)
      frames(30)
      assertEquals("level $level at rest", 0, blank())
      for (k in 1..60) {
        view.jumpTo(19_000 * k / 61)
        frames()
        if (k % 7 == 0) frames(25)
        assertEquals("level $level, jump $k", 0, blank())
      }
      for (k in 1..12) {
        drag(1500f, 500f, 2)
        touch(MotionEvent.ACTION_UP, 400f, 500f)
        frames(k)
        assertEquals("level $level, fling $k", 0, blank())
      }
    }
  }

  @Test fun `in the dark, and with no color known, as in a first sync, no cell is a hole either`() {
    view.colors = GridColors(0xFFEEEEEE.toInt(), 0xFF101014.toInt(), 0xFF8090FF.toInt(), android.graphics.Color.BLACK, 0xFF2A2A30.toInt())
    for (some in listOf(false, true)) {
      fake.arrives = { some && it % 7 == 0L }
      val list = photos(20_000)
      view.submit(list.with(2, IntArray(list.size), list.flags), afresh = true)
      frames(3)
      for (level in 0..Levels.last) {
        view.snapTo(level)
        frames(30)
        assertEquals("level $level", 0, blank())
        for (k in 1..10) {
          view.jumpTo(19_000 * k / 11)
          frames(if (k % 3 == 0) 25 else 1)
          assertEquals("level $level, jump $k", 0, blank())
        }
      }
    }
  }

  @Test fun `a photo with no color known waits in the grey iOS has, not in one close to the page, at every level`() {
    // As the light theme has them: the page, and the skeleton's color, nearly as light.
    view.colors = GridColors(0xFF1D1B1E.toInt(), 0xFFFFF8F9.toInt(), 0xFF8090FF.toInt(), android.graphics.Color.WHITE, 0xFFEDE6EA.toInt())
    fake.arrives = { false }
    val list = photos(20_000)
    view.submit(list.with(2, IntArray(list.size), list.flags), afresh = true)
    frames(3)
    for (level in 0..Levels.last) {
      view.snapTo(level)
      frames(30)
      val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(bitmap))
      val layout = view.model.layout()
      val position = layout.at(WIDTH / 2f, view.model.scroll + 900, false)
      val x = layout.left(position) + layout.cell / 2
      val y = layout.top(position) - view.model.scroll + layout.cell / 2
      near(0xFF777777.toInt(), bitmap.getPixel(x.toInt(), y.toInt()), "level $level")
    }
  }

  // ---- the scrubber

  private fun scrubTo(fraction: Float) {
    drag(1500f, 1300f)
    touch(MotionEvent.ACTION_UP, 400f, 1300f)
    frames(40)
    val x = WIDTH - 10f
    touch(MotionEvent.ACTION_DOWN, x, view.scrubber.handleY)
    assertTrue("the handle was not held", view.scrubber.isActive)
    for (k in 1..10) {
      frames()
      touch(MotionEvent.ACTION_MOVE, x, view.scrubTop + (view.scrubBottom - view.scrubTop) * fraction * k / 10)
    }
  }

  @Test fun `the scrubber runs from just below the header, over the memories, to above the bar the page leaves room for`() {
    show()
    for (lane in listOf(0f, 200f)) {
      view.setRoom(80f, 60f, 220f, 400f, lane)
      // From where the header ends, which is where the memories begin, to above the bar: the owner wants it over the memories
      // (drawn above them), not shortened by them.
      assertTrue("top ${view.scrubTop} lane $lane", view.scrubTop - 24 * dp >= 300f)
      assertTrue("bottom ${view.scrubBottom}", view.scrubBottom + 24 * dp <= HEIGHT - 460f)
      assertTrue("not much more", view.scrubTop - 300f < 40 * dp && HEIGHT - 460f - view.scrubBottom < 40 * dp)
    }
  }

  @Test fun `the scrubber follows the finger and the list goes month by month`() {
    show()
    scrubTo(.5f)
    val mid = view.model.scroll / view.model.maxScroll()
    assertEquals(.5, mid, .05)
    assertTrue(Haptic.DragStart in haptics)
    assertTrue(haptics.any { it == Haptic.FastTick || it == Haptic.Tick })
    touch(MotionEvent.ACTION_UP, WIDTH - 10f, 1000f)
    assertEquals(Haptic.End, haptics.last())
    assertTrue(opened.isEmpty())
  }

  @Test fun `smooth scrubbing stops between months`() {
    view.isSmoothScrubbing = true
    show()
    scrubTo(.5f)
    assertEquals(.5, view.model.scroll / view.model.maxScroll(), .001)
  }

  @Test fun `the handle does not jump when it is grabbed beside its middle`() {
    show()
    drag(1500f, 1300f)
    touch(MotionEvent.ACTION_UP, 400f, 1300f)
    frames(40)
    val before = view.scrubber.handleY
    touch(MotionEvent.ACTION_DOWN, WIDTH - 10f, before + 60)
    assertEquals(before, view.scrubber.handleY, .5f)
    frames()
    touch(MotionEvent.ACTION_MOVE, WIDTH - 10f, before + 61)
    assertEquals("nor when it starts to move", before + 1, view.scrubber.handleY, .5f)
    touch(MotionEvent.ACTION_UP, WIDTH - 10f, before + 60)
  }

  @Test fun `a list that changes while it is scrubbed changes the ribbon with it`() {
    show()
    scrubTo(.5f)
    view.submit(photos(21_000))
    frames(3)
    assertTrue(view.scrubber.isActive)
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(bitmap))
    // What is drawn at the edge, away from the photos, is the ribbon.
    val column = (0 until HEIGHT).map { bitmap.getPixel(WIDTH - 8, it) }.toSet()
    assertTrue("${column.size} colors", column.size > 20)
    touch(MotionEvent.ACTION_UP, WIDTH - 10f, 1000f)
  }

  @Test fun `the system's back gesture leaves the handle alone while it shows`() {
    show()
    assertTrue(view.systemGestureExclusionRects.isEmpty())
    drag(1500f, 1300f)
    touch(MotionEvent.ACTION_UP, 400f, 1300f)
    frames(20)
    assertEquals(1, view.systemGestureExclusionRects.size)
    frames(200)
    assertTrue(view.systemGestureExclusionRects.isEmpty())
  }

  @Test fun `right to left the scrubber is on the left`() {
    view.isRtl = true
    show()
    assertTrue(view.model.metrics.rtl)
    drag(1500f, 1300f)
    touch(MotionEvent.ACTION_UP, 400f, 1300f)
    frames(40)
    touch(MotionEvent.ACTION_DOWN, 10f, view.scrubber.handleY)
    assertTrue(view.scrubber.isActive)
    touch(MotionEvent.ACTION_UP, 10f, 900f)
  }

  @Test fun `a short list has no scrubber`() {
    show(photos(30))
    assertFalse(view.scrubber.isUseful)
  }

  // ---- keys and mice

  private fun key(code: Int, meta: Int = 0) = view.onKeyDown(code, KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0, meta))

  @Test fun `arrows move a cursor, enter opens, space selects`() {
    show()
    assertTrue(key(KeyEvent.KEYCODE_DPAD_RIGHT))
    val start = view.painter.cursor
    assertTrue(key(KeyEvent.KEYCODE_DPAD_DOWN))
    assertEquals(start + 5, view.painter.cursor)
    assertTrue(key(KeyEvent.KEYCODE_DPAD_RIGHT))
    assertTrue(key(KeyEvent.KEYCODE_ENTER))
    assertEquals(listOf(start + 6), opened)
    assertTrue(key(KeyEvent.KEYCODE_SPACE))
    assertEquals(1, selection.size)
    assertTrue(key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.META_SHIFT_ON))
    assertEquals(6, selection.size)
    assertTrue(key(KeyEvent.KEYCODE_DPAD_UP))
    assertFalse("the focus goes on past the first row", key(KeyEvent.KEYCODE_DPAD_UP) && key(KeyEvent.KEYCODE_DPAD_UP))
  }

  @Test fun `the cursor is kept on screen, and a finger takes it away`() {
    show()
    repeat(40) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
    assertNotNull(view.rectOf(view.painter.cursor))
    tap(view.model.topPosition() + 5)
    assertEquals(-1, view.painter.cursor)
  }

  @Test fun `pages, home and end`() {
    view.policy = MotionPolicy.Reduced
    show()
    assertTrue(key(KeyEvent.KEYCODE_PAGE_DOWN))
    val page = view.model.scroll
    assertTrue(page > 500)
    assertTrue(key(KeyEvent.KEYCODE_MOVE_END))
    assertEquals(view.model.maxScroll(), view.model.scroll, 1.0)
    assertTrue(key(KeyEvent.KEYCODE_MOVE_HOME))
    assertEquals(0.0, view.model.scroll, 1.0)
  }

  @Test fun `control and plus or minus zoom, and nothing else does with them`() {
    view.policy = MotionPolicy.Reduced
    show()
    assertTrue(key(KeyEvent.KEYCODE_MINUS, KeyEvent.META_CTRL_ON))
    assertEquals(3, view.model.settled)
    assertTrue(key(KeyEvent.KEYCODE_EQUALS, KeyEvent.META_CTRL_ON))
    assertEquals(2, view.model.settled)
    assertFalse(key(KeyEvent.KEYCODE_MINUS))
  }

  @Test fun `a wheel scrolls, and zooms with control`() {
    view.policy = MotionPolicy.Reduced
    show()
    wheel(-3f, 0)
    assertTrue(view.model.scroll > 0)
    wheel(-1f, KeyEvent.META_CTRL_ON)
    assertEquals(3, view.model.settled)
  }

  private fun wheel(by: Float, meta: Int) {
    val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
    val coords = MotionEvent.PointerCoords().apply { x = 400f; y = 900f; setAxisValue(MotionEvent.AXIS_VSCROLL, by) }
    view.onGenericMotionEvent(MotionEvent.obtain(time, time, MotionEvent.ACTION_SCROLL, 1, arrayOf(properties), arrayOf(coords), meta, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0))
  }

  @Test fun `the second button selects at once`() {
    show()
    val (x, y) = middle(6)
    touch(MotionEvent.ACTION_DOWN, x, y, buttons = MotionEvent.BUTTON_SECONDARY)
    assertEquals(1, selection.size)
    touch(MotionEvent.ACTION_UP, x, y)
  }

  // ---- a screen reader

  private val provider: AccessibilityNodeProvider get() = view.accessibilityNodeProvider

  private fun listen() = shadowOf(activity.getSystemService(AccessibilityManager::class.java)).run {
    setEnabled(true)
    setTouchExplorationEnabled(true)
  }

  private fun children(): List<Int> = ArrayList<Int>().also(view.nodes::visible)

  private fun node(id: Int): AccessibilityNodeInfo = provider.createAccessibilityNodeInfo(id)!!

  @Suppress("DEPRECATION")
  private fun boundsOf(id: Int) = Rect().also(node(id)::getBoundsInParent)

  private fun idAt(position: Int): Int = middle(position).let { (x, y) -> view.nodes.at(x, y) }

  @Test fun `every photo says what it is, when it was taken and what is unusual`() {
    val flags = intArrayOf(32, 1 or 32, 64, 4 or 32 or 64, 2 or 32, 16 or 32)
    val list = snapshotOf(LongArray(6) { it + 1L }, flags) { 20_000 - it / 3 }
    show(list)
    assertEquals(
      listOf("Image, 2024-10-04", "Video, 2024-10-04", "Image, 2024-10-04, Not backed up yet", "Image, 2024-10-03, Favorite", "Motion photo, 2024-10-03", "Stack, 2024-10-03"),
      (0..5).map { node(idAt(it)).contentDescription.toString() },
    )
  }

  @Test fun `what only its facts know is said too`() {
    val words = PlainGridWords
    val rules = MarkRules()
    assertEquals("Video, 0:07, D, In 2 spaces", tileLabel(33, "D", TileFacts(marks(1, duration = 7400, spaces = 2)) { "$it" }, TileUploads.NONE, rules, words))
    assertEquals("Stack of 3, D", tileLabel(48, "D", TileFacts(marks(1, stack = 3)) { "$it" }, TileUploads.NONE, rules, words))
    assertEquals("Animated image, D, In a space", tileLabel(32, "D", TileFacts(marks(1, animated = true, spaces = 1, color = "red")) { "$it" }, TileUploads.NONE, rules, words))
    assertEquals("Image, D, Uploading", tileLabel(64, "D", null, .5f, rules, words))
    assertEquals("Image, D, Upload failed", tileLabel(64, "D", null, TileUploads.FAILED, rules, words))
    assertEquals("Image, D", tileLabel(64, "D", null, TileUploads.NONE, rules.copy(storage = false), words))
  }

  @Test fun `the grid is a collection, and a photo has its place in it`() {
    show(photos(2000))
    val host = view.createAccessibilityNodeInfo()
    assertEquals(5, host.collectionInfo.columnCount)
    assertEquals(400, host.collectionInfo.rowCount)
    // Not the last column, where the scrubber is over the photo.
    val item = node(idAt(8)).collectionItemInfo
    assertEquals(1, item.rowIndex)
    assertEquals(3, item.columnIndex)
    assertTrue(host.isScrollable)
  }

  @Test fun `where each is on screen`() {
    show()
    val bounds = boundsOf(idAt(5))
    val (x, y) = middle(5)
    assertTrue(bounds.contains(x.toInt(), y.toInt()))
    assertEquals(view.model.layout().cell, bounds.width().toFloat(), 2f)
  }

  @Test fun `a double tap opens, a custom action and a long one select`() {
    show()
    val id = idAt(6)
    assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null))
    assertEquals(listOf(6), opened)
    assertTrue(provider.performAction(id, GridNodes.SELECT, null))
    assertTrue(node(id).isSelected)
    assertEquals("Deselect", node(id).actionList.first { it.id == GridNodes.SELECT }.label)
    assertTrue(provider.performAction(idAt(7), AccessibilityNodeInfo.ACTION_CLICK, null))
    assertEquals("while selecting, a double tap selects", 2, selection.size)
    assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
    assertEquals(1, selection.size)
  }

  @Test fun `read-only offers no selecting`() {
    show()
    view.isSelectable = false
    val actions = node(idAt(6)).actionList.map { it.id }
    assertFalse(GridNodes.SELECT in actions)
    assertFalse(AccessibilityNodeInfo.ACTION_LONG_CLICK in actions)
    assertFalse(provider.performAction(idAt(6), GridNodes.SELECT, null))
  }

  @Test fun `zooming is an action of the grid, as far as there is a level`() {
    view.policy = MotionPolicy.Reduced
    show()
    fun offered() = view.createAccessibilityNodeInfo().actionList.mapNotNull { it.label?.toString() }
    assertTrue(offered().containsAll(listOf("Larger photos", "Smaller photos")))
    assertTrue(view.performAccessibilityAction(GridNodes.ZOOM_OUT, null))
    assertEquals(3, view.model.settled)
    view.snapTo(0)
    assertFalse("Larger photos" in offered())
    view.snapTo(Levels.last)
    assertFalse("Smaller photos" in offered())
  }

  @Test fun `scrolling is an action as long as there is more`() {
    view.policy = MotionPolicy.Reduced
    show()
    assertFalse(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD in view.createAccessibilityNodeInfo().actionList)
    assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
    assertTrue(view.model.scroll > 0)
    assertTrue(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD in view.createAccessibilityNodeInfo().actionList)
  }

  @Test fun `headings are headings and select their day`() {
    view.setStyle(GridStyle(dayHeadings = true))
    show()
    val heading = children().map { it to node(it) }.first { it.second.isHeading }
    assertTrue(heading.second.contentDescription.toString().endsWith("photos"))
    assertTrue(provider.performAction(heading.first, AccessibilityNodeInfo.ACTION_CLICK, null))
    assertTrue(selection.size > 0)
    @Suppress("DEPRECATION") assertTrue(node(heading.first).isChecked)
  }

  @Test fun `on dense levels the months are found, on the furthest the years`() {
    show(photos(60_000), level = 4)
    val months = children().filter { it != 0 }.map(::node)
    assertTrue(months.isNotEmpty() && months.all { it.isHeading })
    assertTrue(months.first().contentDescription.toString(), Regex("\\d+/\\d+, \\d+ photos").matches(months.first().contentDescription))
    show(photos(60_000), level = 5)
    val years = children().filter { it != 0 }.map(::node)
    assertTrue(Regex("\\d{4}, \\d+ photos").matches(years.first().contentDescription))
    children().forEach { assertFalse(boundsOf(it).isEmpty) }
  }

  /** By relevance nothing starts anywhere, so no level has a month or a year under a finger. */
  @Test fun `a finger on a list ranked by relevance finds its photos where they are large, and the grid itself on dense levels`() {
    listen()
    fun byRelevance(n: Int, days: IntArray) = IndexSnapshot(
      1, n, null, LongArray(n) { it + 1L }, days, IntArray(n), IntArray(n) { TileFlags.ON_SERVER }, days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray(), TimelineOrder.Ranked,
    )
    // As a search gives them: without days, or each photo with its own.
    for (list in listOf(byRelevance(2_000, IntArray(2_000)), byRelevance(2_000, IntArray(2_000) { 20_000 - it * 7 % 900 }), byRelevance(1, IntArray(1)))) {
      view.submit(list, afresh = true)
      for (level in 0..Levels.last) {
        view.snapTo(level)
        frames(2)
        val (x, y) = middle(0)
        val event = MotionEvent.obtain(time, time, MotionEvent.ACTION_HOVER_ENTER, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        view.dispatchGenericMotionEvent(event)
        event.recycle()
        val found = "${list.size} photos, level $level"
        if (level <= Levels.TOUCHED) assertTrue(found, node(view.nodes.at(x, y)).contentDescription.startsWith("Image, "))
        else assertEquals(found, ExploreByTouchHelper.INVALID_ID, view.nodes.at(x, y))
        children().forEach { node(it) }
        provider.performAction(0, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
      }
    }
    assertTrue("larger photos are one action away", view.createAccessibilityNodeInfo().actionList.any { it.id == GridNodes.ZOOM_IN })
  }

  @Test fun `the scrubber says where it is and moves a month`() {
    show()
    val scrubber = node(0)
    assertEquals("Position in time", scrubber.contentDescription)
    assertEquals(0f, scrubber.rangeInfo.current, .5f)
    val before = scrubber.stateDescription.toString()
    assertTrue(provider.performAction(0, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
    assertTrue(node(0).stateDescription.toString() != before)
    assertTrue(provider.performAction(0, android.R.id.accessibilityActionSetProgress, Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 50f) }))
    assertEquals(50f, node(0).rangeInfo.current, 5f)
    assertTrue(provider.performAction(0, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
  }

  /** Each photo with its own day, in no order of days. */
  private fun ranked(of: IndexSnapshot): IndexSnapshot {
    val days = IntArray(of.size) { of.days[(it * 7L % of.size).toInt()] }
    val sections = days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray()
    return IndexSnapshot(1, of.size, null, LongArray(of.size) { it + 1L }, days, IntArray(of.size), IntArray(of.size) { TileFlags.ON_SERVER }, sections, TimelineOrder.Ranked)
  }

  @Test fun `each photo of a list ranked by relevance says its day, and no day, month or year is announced`() {
    val list = ranked(photos(2_000))
    show(list)
    view.setStyle(GridStyle(dayHeadings = true))
    frames(2)
    for (at in 0..3) assertEquals("Image, ${java.time.LocalDate.ofEpochDay(list.days[at].toLong())}", node(idAt(at)).contentDescription.toString())
    for (level in 0..Levels.last) {
      view.snapTo(level)
      frames(2)
      assertEquals("level $level", Arrangement.Flow, view.model.layout().arrangement)
      assertEquals("level $level", 0, view.model.layout().marks.size)
      assertTrue("level $level", children().none { node(it).isHeading })
    }
  }

  @Test fun `a list ranked by relevance that has none of the photos on screen starts at its top`() {
    val list = photos(20_000)
    show(list)
    view.jumpTo(10_000)
    frames(2)
    val ranked = ranked(photos(2_000)).let { of -> IndexSnapshot(2, of.size, LongArray(of.size) { 7 }, LongArray(of.size) { it + 1L }, of.days, of.colors, of.flags, of.sectionStarts, of.order) }
    view.submit(ranked)
    frames(2)
    assertTrue("not at ${view.model.topPosition()}", view.model.topShows())
  }

  @Test fun `a list ranked by relevance has a scrubber that says where in it it is, not when`() {
    val dated = photos(2_000)
    show(ranked(dated))
    assertTrue("a ranked list is scrubbed too", view.scrubber.isUseful)
    assertEquals("1 / 2000", node(0).stateDescription.toString())
    assertTrue(provider.performAction(0, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
    frames(2)
    val said = node(0).stateDescription.toString()
    assertTrue(said, Regex("\\d+ / 2000").matches(said) && said != "1 / 2000")
  }

  @Test fun `the focus stays on its photo when the list changes around it`() {
    listen()
    val list = photos(20_000)
    show(list)
    view.jumpTo(5000)
    frames(2)
    val id = idAt(5009)
    assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
    val said = node(id).contentDescription.toString()
    view.submit(plus(list, 900_001, 900_002))
    frames(40)
    assertEquals(id, view.nodes.accessibilityFocusedVirtualViewId)
    assertEquals(said, node(id).contentDescription.toString())
    assertEquals(id, idAt(5011))
  }

  @Test fun `the focus goes on to the row that stands for its photo`() {
    listen()
    val list = photos(20_000)
    show(list)
    val id = idAt(9)
    provider.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    val keys = LongArray(list.size) { if (it == 9) 777_777L else list.keyLow(it) }
    view.submit(snapshotOf(keys, successors = RowSuccessors(longArrayOf(list.keyLow(9)), longArrayOf(777_777L))) { list.days[it] })
    frames(40)
    assertEquals(id, idAt(9))
    assertTrue(node(id).contentDescription.isNotEmpty())
  }

  @Test fun `a photo that has gone is a node that says nothing and does nothing`() {
    show(photos(50))
    val id = idAt(9)
    view.submit(photos(50).let { old -> snapshotOf(LongArray(5) { old.keyLow(it) }) { old.days[it] } })
    frames(30)
    assertEquals("", node(id).contentDescription.toString())
    assertFalse(provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null))
  }

  // ---- pictures

  @Test fun `nothing is asked for in a fling nobody can read, or while the page flies in`() {
    show()
    frames(5)
    val before = fake.requested.size
    view.hold = true
    view.jumpTo(15_000)
    frames(10)
    assertEquals(before, fake.requested.size)
    view.hold = false
    frames(5)
    assertTrue(fake.requested.size > before)
  }

  // ---- it never falls over

  // ---- one a row at each photo's own shape

  /** The first photo from [from] on that is half again as tall as it is wide. */
  private fun tallFrom(from: Int): Int = view.model.layout(0).let { layout -> (from until from + 12).first { layout.cellHeight(it) == layout.cell * 1.5f } }

  @Test fun `at one a row each photo is found where it stands at its shape, by a finger, the keys and a screen reader`() {
    val list = photos(2000).shaped()
    show(list, 0)
    val layout = view.model.layout()
    assertTrue(layout.isShaped)
    val tall = tallFrom(600)
    view.jumpTo(tall)
    frames(2)
    // Near its foot, where a square would have ended long before.
    val y = (layout.top(tall) - view.model.scroll + layout.cellHeight(tall) * .9).toFloat()
    touch(MotionEvent.ACTION_DOWN, WIDTH / 2f, y)
    frames(2)
    touch(MotionEvent.ACTION_UP, WIDTH / 2f, y)
    frames()
    assertEquals(listOf(tall), opened)
    assertEquals(layout.cellHeight(tall), view.rectOf(list.key(tall))!!.height(), .5f)
    assertEquals(layout.cellHeight(tall), boundsOf(idAt(tall)).height().toFloat(), 1f)
    assertTrue(boundsOf(idAt(tall)).contains(WIDTH / 2, y.toInt()))
    // Down goes to the next photo and up to the one before, however tall each is: from one twice as tall as wide, past a panorama.
    val twice = (tall until tall + 12).first { layout.cellHeight(it) == layout.cell * 2 && layout.cellHeight(it - 1) == layout.cell / 4 }
    view.jumpTo(twice)
    frames(2)
    assertTrue(key(KeyEvent.KEYCODE_DPAD_DOWN))
    assertEquals(twice, view.painter.cursor)
    assertTrue(key(KeyEvent.KEYCODE_DPAD_DOWN))
    assertEquals(twice + 1, view.painter.cursor)
    assertTrue(key(KeyEvent.KEYCODE_DPAD_UP))
    assertTrue(key(KeyEvent.KEYCODE_DPAD_UP))
    assertEquals(twice - 1, view.painter.cursor)
  }

  @Test fun `at one a row the scrubber goes month by month to the oldest, each under the header`() {
    val list = photos(20_000).shaped()
    show(list, 0)
    val layout = view.model.layout()
    val oldest = periodStarts(list, Period.Month).last()
    scrubTo(1f)
    touch(MotionEvent.ACTION_UP, WIDTH - 10f, 1000f)
    frames(10)
    val under = layout.top(oldest) - layout.header - view.model.metrics.readFrom
    assertEquals(under.coerceAtMost(view.model.maxScroll()), view.model.scroll, 1.0)
    assertTrue(oldest in view.model.topPosition()..view.model.bottomPosition())
  }

  @Test fun `whole pictures are asked for at one and three a row only, and are let go further out`() {
    fake.shapeOf = { 1.5f }
    show(photos(2000).shaped(), 2)
    assertNull("five a row never makes them", fake.pictures.wholesMade)
    view.snapTo(1)
    frames(6)
    assertTrue("three a row asks for those around the middle", fake.wholes.size in 10..25)
    view.snapTo(0)
    frames(6)
    val shown = view.model.topPosition()
    assertTrue("one a row shows them, as sharp as it wants them", view.model.snapshot!!.keyLow(shown) to TileTier.Large.side in fake.wholeSides)
    assertTrue(fake.pictures.wholesMade!!.bytes > 0)
    view.zoomTo(2)
    frames(60)
    assertEquals(2, view.model.settled)
    assertEquals("held no longer", 0L, fake.pictures.wholesMade!!.bytes)
  }

  @Test fun `every level, style, size and direction with every list`() {
    // Every size plainly, each of the three styles alone, and all three on the largest list: 9 of the 40 combinations,
    // every level in each. The full product was 280 rounds of about 20 frames each, 19 s.
    val plain = listOf(0, 1, 3, 400, 200_000).map { Combination(it) }
    val styled = listOf(Combination(400, rtl = true), Combination(400, headings = true), Combination(400, shaped = true), Combination(200_000, true, true, true))
    for ((size, rtl, headings, shaped) in plain + styled) {
      view.isRtl = rtl
      view.setStyle(GridStyle(dayHeadings = headings))
      val photos = { n: Int -> photos(n).let { if (shaped) it.shaped() else it } }
      view.submit(photos(size), afresh = true)
      for (level in 0..Levels.last) {
        view.zoomTo(level)
        frames(4)
        view.snapTo(level)
        frames(1)
        view.jumpTo(size - 1)
        frames(1)
        children().forEach { node(it) }
        view.scrollToTop()
        frames(1)
        view.submit(photos((size - 1).coerceAtLeast(0)))
        view.submit(photos(size))
        frames(2)
        // Two fingers half-way to the next level, and let go.
        two(MotionEvent.ACTION_DOWN, 500f to 900f, 500f to 900f)
        two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 700f, 500f to 1700f)
        for (k in 1..6) {
          frames()
          two(MotionEvent.ACTION_MOVE, 500f to 700f + k * 25, 500f to 1700f - k * 25)
        }
        two(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 850f, 500f to 1550f)
        touch(MotionEvent.ACTION_UP, 500f, 850f)
        frames(3)
      }
    }
    assertTrue(abs(view.model.scroll) >= 0)
  }

  @Test fun `taken off the screen in the middle of everything it comes back`() {
    show()
    drag(1500f, 1000f, 3)
    frame.removeView(view)
    frame.addView(view)
    frames(3)
    two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 500f to 700f, 500f to 1700f)
    two(MotionEvent.ACTION_MOVE, 500f to 800f, 500f to 1500f)
    frame.removeView(view)
    frames(2)
    frame.addView(view)
    frames(3)
    assertFalse(view.model.isZooming)
  }

  private data class Combination(val size: Int, val rtl: Boolean = false, val headings: Boolean = false, val shaped: Boolean = false)

  private companion object {
    const val WIDTH = 1080
    const val HEIGHT = 2400
  }
}
