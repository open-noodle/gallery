package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.RowSuccessors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Two-finger pinches of every kind, frame by frame: how far what is held strays from the fingers, and what else moves. */
class GridModelTest {
  private class Pose(val x: Float, val y: Float, val span: Float)

  private var reduced = false
  private var ready: (DrawnGrid) -> Boolean = { true }
  private val ticks = ArrayList<Int>()
  private val model = GridModel({ reduced }, { ready(it) }, ticks::add)

  private fun start(level: Int, place: Float, metrics: GridMetrics = PHONE, size: Int = 60_000, headings: Boolean = false) {
    model.resize(metrics)
    model.restyle(GridStyle(dayHeadings = headings))
    model.show(photos(size))
    model.snapTo(level)
    if (place > 0f) model.jumpTo(((size - 1) * place).toInt())
    model.frame(FRAME)
  }

  private fun levels() = (0..Levels.last).map { model.layout(it).let { l -> Triple(l.arrangement, l.period, l.cols) } }

  @Test
  fun `seven levels, the furthest with tiles half the size of the one before, every one a flow without day headings`() {
    start(Levels.START, 0f)
    // 1080 px at 2.625 is a 411 dp phone: an odd number of photos to a row, so the middle column stays in the middle.
    assertEquals(
      listOf(
        Triple(Arrangement.Flow, Period.Day, 1), Triple(Arrangement.Flow, Period.Day, 3), Triple(Arrangement.Flow, Period.Day, 5),
        Triple(Arrangement.Flow, Period.Month, 7), Triple(Arrangement.Flow, Period.Month, 11), Triple(Arrangement.Flow, Period.Year, 15),
        Triple(Arrangement.Flow, Period.Year, 37),
      ),
      levels(),
    )
  }

  @Test
  fun `with day headings years are blocks with a gap at the furthest level only, the one before flows with year chips`() {
    start(Levels.START, 0f, headings = true)
    assertEquals(
      listOf(Arrangement.Headings, Arrangement.Headings, Arrangement.Headings, Arrangement.Flow, Arrangement.Flow, Arrangement.Flow, Arrangement.Gaps),
      levels().map { it.first },
    )
    assertEquals(listOf(Period.Month, Period.Month, Period.Year, Period.Year), levels().drop(3).map { it.second })
  }

  @Test
  fun `densities saved before the seventh level mean what they meant`() {
    start(Levels.START, 0f)
    for (saved in 0..5) {
      model.snapTo(saved)
      assertEquals(saved, model.settled)
    }
    assertEquals(listOf(0, 1, 2, 2, 3), (2..6).map(Levels::of))
    model.snapTo(Levels.last)
    assertEquals(6, model.settled)
  }

  /** What the eye follows: the grid that covers most. */
  private fun shown(): DrawnGrid {
    var best = model.drawn[0]
    for (i in 0 until model.drawnCount) model.drawn[i].let { if (it.alpha >= .5f && it.isMain) best = it }
    return best
  }

  private class Seen {
    var frames = 0
    var errorX = 0f
    var errorY = 0f
    var slide = 0f
    var row = 0f

    /** How far across the held point went from the fingers, in cells on screen at the time. */
    var cells = 0f
  }

  private var item = -1
  private var u = 0f
  private var v = 0f

  // A place in the cell, 0 to 1, or in the gap after it, 1 to 2, as the model holds it: fingers between two photos are in a gap,
  // which is as wide in two levels as the cells are not. Down the screen a cell is as tall as its photo's shape makes it.
  private fun share(layout: GridLayout, at: Float, cell: Float = layout.cell) = if (at <= cell) at / cell else 1 + (at - cell) / layout.gap

  private fun place(layout: GridLayout, share: Float, cell: Float = layout.cell) = if (share <= 1f) share * cell else cell + (share - 1) * layout.gap

  private fun grasp(x: Float, y: Float) {
    val grid = shown()
    val cx = (x - grid.originX) / grid.scale
    val cy = (y - grid.originY) / grid.scaleY
    item = grid.layout.at(cx, cy, false)
    u = share(grid.layout, cx - grid.layout.left(item))
    v = share(grid.layout, (cy - grid.layout.top(item)).toFloat(), grid.layout.cellHeight(item))
  }

  private fun point(grid: DrawnGrid) =
    grid.originX + (grid.layout.left(item) + place(grid.layout, u)) * grid.scale to
      (grid.originY + (grid.layout.top(item) + place(grid.layout, v, grid.layout.cellHeight(item))) * grid.scaleY).toFloat()

  private fun look(seen: Seen, x: Float, y: Float) {
    val grid = shown()
    if (grid.layout.isFlow) {
      val (px, py) = point(grid)
      seen.errorX = max(seen.errorX, abs(px - x))
      seen.errorY = max(seen.errorY, abs(py - y))
      seen.cells = max(seen.cells, abs(px - x) / (grid.layout.cell * grid.scale))
    }
    seen.frames++
    val first = model.drawn[0]
    for (k in 1 until model.drawnCount) {
      val other = model.drawn[k]
      if (other.alpha < .02f) continue
      val cell = first.layout.pitch * first.scale
      val off = (first.originX - other.originX).mod(cell)
      seen.slide = max(seen.slide, min(off, cell - off))
      if (!first.layout.isFlow || !other.layout.isFlow) continue
      for (i in item - 4..item + 4) {
        if (i !in 0 until model.size || first.layout.top(i) != first.layout.top(item) || other.layout.top(i) != other.layout.top(item)) continue
        val dx = first.originX + first.layout.left(i) * first.scale - other.originX - other.layout.left(i) * other.scale
        val dy = first.originY + first.layout.top(i) * first.scale - other.originY - other.layout.top(i) * other.scale
        seen.row = max(seen.row, hypot(dx, dy.toFloat()))
      }
    }
  }

  private fun pinch(ms: Int, hold: Int = 0, pose: (Float) -> Pose): Seen {
    val seen = Seen()
    val from = pose(0f)
    model.pinchBegin(from.x, from.y, from.span)
    model.frame(FRAME)
    grasp(from.x, from.y)
    var t = 0f
    while (t < ms + hold) {
      t += FRAME * 1000
      val now = pose((t / ms).coerceAtMost(1f))
      model.pinchTrack(now.x, now.y, now.span, t.toLong())
      model.frame(FRAME)
      look(seen, now.x, now.y)
    }
    time = t.toLong()
    return seen
  }

  private var time = 0L

  /** Until nothing moves: the largest step of the held point while the spring is at work, and after it. */
  private fun settle(cancelled: Boolean = false): Pair<Float, Float> {
    model.pinchEnd(time, cancelled)
    var during = 0f
    var after = 0f
    var before = point(shown())
    repeat(200) {
      val wasZooming = model.isZooming
      val more = model.frame(FRAME)
      val now = point(shown())
      val step = hypot(now.first - before.first, now.second - before.second)
      if (wasZooming) during = max(during, step) else after = max(after, step)
      before = now
      if (!more) return during to after
    }
    throw AssertionError("it never settles")
  }

  private val big get() = model.metrics.height * .42f

  private fun line(x: Float, y: Float, from: Float, to: Float): (Float) -> Pose =
    { f -> Pose(model.metrics.width * x, model.metrics.height * y, big * (from + (to - from) * f)) }

  private data class Case(val name: String, val level: Int, val ms: Int, val hold: Int, val pose: (Float) -> Pose)

  private fun cases() = listOf(
    Case("out slow", 2, 1100, 0, line(.3f, .45f, 1f, .55f)),
    Case("out fast", 2, 180, 0, line(.7f, .5f, 1f, .5f)),
    Case("in slow", 3, 1100, 0, line(.75f, .5f, .5f, 1f)),
    Case("in fast", 4, 180, 0, line(.3f, .4f, .5f, .9f)),
    Case("in to the largest", 1, 700, 0, line(.7f, .5f, .6f, 1f)),
    Case("all levels", 1, 1500, 0, line(.6f, .5f, 1f, .14f)),
    Case("reversed", 2, 1400, 0) { f -> Pose(model.metrics.width * .65f, model.metrics.height * .5f, big * (1 - .5f * sin(f * PI.toFloat()))) },
    Case("held", 3, 300, 700, line(.4f, .5f, 1f, .7f)),
    Case("moving", 3, 900, 0) { f -> Pose(model.metrics.width * (.35f + .3f * f), model.metrics.height * (.6f - .2f * f), big * (1 - .45f * f)) },
    Case("two out", 2, 900, 0, line(.4f, .5f, 1f, .34f)),
    Case("two in", 4, 900, 0, line(.4f, .5f, .34f, 1f)),
  )

  @Test fun `in the middle of the library the held point stays exactly under the fingers down the screen, and across goes no further than a cell`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true), TABLET)) for (case in cases()) {
      start(case.level, .5f, metrics)
      val seen = pinch(case.ms, case.hold, case.pose)
      assertTrue("${case.name}: nothing was seen", seen.frames > 5)
      // Across, the photo goes into its place in the block of columns under the fingers (iOS).
      assertTrue("${case.name}: x ${seen.cells} cells", seen.cells <= 1f)
      assertTrue("${case.name}: y ${seen.errorY}", seen.errorY < .1f)
    }
  }

  @Test fun `the row under the fingers is the same in both grids, and their cells lie on each other`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true), TABLET)) for (case in cases()) {
      start(case.level, .5f, metrics)
      val seen = pinch(case.ms, case.hold, case.pose)
      // Levels differ in how wide the gap is, next to a cell: no more than that, in proportion to the photos. The nearest levels have
      // a phone's columns on any width, so a tablet's photos there, and how far off they lie, are twice a phone's.
      // Far out photos touch, so the whole gap of a nearer level is the difference, and between two levels that is drawn a little enlarged.
      val gap = 1.1f * 2.5f * metrics.dp * max(1f, metrics.width / metrics.dp / 411f)
      assertTrue("${metrics.width} ${case.name}: row ${seen.row}", seen.row < gap)
      assertTrue("${case.name}: cells ${seen.slide}", seen.slide < gap)
    }
  }

  @Test fun `neither end of the list leaves its place`() {
    for (case in cases()) {
      start(case.level, 0f)
      val top = model.headEnd
      val from = case.pose(0f)
      model.pinchBegin(from.x, from.y, from.span)
      for (f in 1..60) {
        case.pose(f / 60f).let { model.pinchTrack(it.x, it.y, it.span, f * 16L) }
        model.frame(FRAME)
        assertTrue("${case.name}: the top came away by ${model.edge - top}", model.edge <= top + .01f)
      }
      settle0()
      start(case.level, 1f)
      model.scrollTo(1e9)
      model.frame(FRAME)
      model.pinchBegin(from.x, from.y, from.span)
      for (f in 1..60) {
        case.pose(f / 60f).let { model.pinchTrack(it.x, it.y, it.span, f * 16L) }
        model.frame(FRAME)
        for (i in 0 until model.drawnCount) model.drawn[i].let {
          val end = it.originY + (it.layout.height - it.layout.bottomPad) * it.scale
          assertTrue("${case.name}: the end came away", end >= PHONE.height - it.layout.bottomPad - .1)
        }
      }
      settle0()
    }
  }

  private fun settle0() {
    model.pinchEnd(2000, false)
    repeat(200) { if (!model.frame(FRAME)) return }
    throw AssertionError("it never settles")
  }

  @Test fun `settling is one movement that ends where it ends`() {
    for (case in cases()) for (place in listOf(.3f, .5f, .8f)) {
      start(case.level, place)
      pinch(case.ms, case.hold, case.pose)
      val (_, after) = settle()
      assertFalse(model.isZooming)
      // A level with gaps between the years has the photo elsewhere in its row.
      if (model.layout().isFlow) assertTrue("${case.name} at $place: $after px after the spring", after < 1f)
    }
  }

  @Test fun `fingers that wander sideways take the grid along, and let go it keeps the whole cells of that`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true))) for ((across, column) in listOf(-.4f to 0, -.2f to 2, .2f to 4, .4f to 6)) {
      start(2, .5f, metrics)
      val layout = model.layout()
      // The middle photo of five, out to seven a row: the middle of seven, then as many cells aside as the fingers went.
      val x = 2 * layout.pitch + layout.cell / 2
      val y = model.metrics.height * .5f
      val photo = layout.at(x, model.scroll + y, false)
      val ratio = model.layout(3).pitch / layout.pitch
      pinch(900, 200) { f -> Pose(x + model.metrics.width * across * f, y, 600f * (1 + (ratio - 1) * f)) }
      settle()
      assertEquals(3, model.settled)
      assertEquals("$across rtl ${metrics.rtl}", column, model.layout().visual(photo))
    }
  }

  // ---- the block of columns under the fingers (iOS)

  /** Pinches at [x] across, half-way down, from [from] to exactly the size of [to], and lets go after the fingers stood still. */
  private fun pinchExactly(from: Int, to: Int, x: Float, metrics: GridMetrics = PHONE): Int {
    start(from, .5f, metrics)
    val y = model.metrics.height * .5f
    val photo = model.layout().at(x, model.scroll + y, false)
    val ratio = model.layout(to).pitch / model.layout().pitch
    pinch(500, 200) { f -> Pose(x, y, 600f * (1 + (ratio - 1) * f)) }
    return photo
  }

  private fun columnX(column: Int) = model.layout().let { column * it.pitch + it.cell / 2 }

  @Test fun `a pinch in goes into the block of columns under the fingers, the left, middle or right three of five`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true))) for ((from, to) in listOf(1 to 0, 2 to 1, 3 to 2)) {
      start(2, .5f, metrics)
      val photo = pinchExactly(2, 1, columnX(from), metrics)
      settle()
      assertEquals(1, model.settled)
      assertEquals("column $from, rtl ${metrics.rtl}", to, model.layout().visual(photo))
    }
  }

  @Test fun `a pinch out makes the three columns the left, middle or right three of five, as the fingers are`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true))) for ((from, to) in listOf(0 to 0, 1 to 2, 2 to 4)) {
      start(1, .5f, metrics)
      val photo = pinchExactly(1, 2, columnX(from), metrics)
      settle()
      assertEquals(2, model.settled)
      assertEquals("column $from, rtl ${metrics.rtl}", to, model.layout().visual(photo))
    }
  }

  @Test fun `the middle photo stays in the middle at every level, on a tablet too`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true), TABLET)) for (to in listOf(1, 3, 6)) {
      start(2, .5f, metrics)
      val photo = pinchExactly(2, to, columnX(model.layout().cols / 2), metrics)
      settle()
      assertEquals(to, model.settled)
      assertEquals("level $to on ${metrics.width}", model.layout().cols / 2, model.layout().visual(photo))
    }
  }

  @Test fun `at a whole level the grid meets both edges of the screen, so nothing moves when the fingers lift`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true), TABLET)) {
      for ((from, to) in listOf(2 to 1, 2 to 3, 3 to 2, 1 to 0, 0 to 1, 5 to 6, 6 to 5, 4 to 2)) for (across in listOf(.13f, .3f, .5f, .62f, .87f)) {
        val x = metrics.width * across
        pinchExactly(from, to, x, metrics)
        val grid = (0 until model.drawnCount).map { model.drawn[it] }.first { it.level == to && it.isMain }
        val name = "$from to $to at $across on ${metrics.width}${if (metrics.rtl) " rtl" else ""}"
        assertEquals("$name: scale", 1f, grid.scale, .001f)
        assertEquals("$name: left edge", 0f, grid.originX, .5f)
        val (during, after) = settle()
        assertTrue("$name: $during px after the lift", during < .5f)
        assertTrue("$name: $after px after the spring", after < .5f)
        assertEquals(to, model.settled)
      }
    }
  }

  // ---- the nearest level at each photo's own shape (iOS)

  private fun startShaped(level: Int, place: Float, metrics: GridMetrics = PHONE, size: Int = 6_000) {
    model.resize(metrics)
    model.restyle(GridStyle())
    model.show(photos(size).shaped())
    model.snapTo(level)
    if (place > 0f) model.jumpTo(((size - 1) * place).toInt())
    model.frame(FRAME)
  }

  private fun grids() = (0 until model.drawnCount).map { model.drawn[it] }

  @Test fun `at one a row each photo stands whole at its shape, and jumping, reading and nudging go by those heights`() {
    startShaped(0, .5f)
    val layout = model.layout()
    assertTrue(layout.isShaped)
    assertTrue("whole pictures", shown().whole)
    assertEquals(layout.cell * 1.5f, layout.cellHeight(3001))
    for (p in listOf(2999, 3000, 3001, 3004)) {
      model.jumpTo(p)
      assertEquals(p, model.topPosition())
    }
    // A tall photo below the bar is brought up until its foot is above it, not only its top square.
    model.jumpTo(2995)
    val bottom = PHONE.height - PHONE.bottomInset - min(PHONE.foot, 110 * PHONE.dp)
    val tall = (2996..3020).first { layout.cellHeight(it) == layout.cell * 1.5f && layout.top(it) - model.scroll > bottom - layout.cell }
    assertTrue(model.nudge(tall))
    assertEquals(bottom.toDouble(), layout.top(tall) + layout.cellHeight(tall) - model.scroll, .5)
    // A list that knows no shapes keeps squares there; other levels always do.
    assertFalse(model.layout(1).isShaped)
    start(0, .5f)
    assertFalse(model.layout().isShaped)
  }

  /** The span that has the grid pinched from three a row [f] of the way to one a row (0 there, 1 at three). */
  private fun spanAt(f: Float, from: Float = 600f): Float {
    val near = model.layout(0).pitch
    val far = model.layout(1).pitch
    return from * exp(ln(near) + (ln(far) - ln(near)) * f) / far
  }

  @Test fun `from three a row the grid alone grows and every row stretches alike, until the pinched photo stands at its shape`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true))) for (column in 0..2) for (place in listOf(.1f, .5f)) {
      startShaped(1, place, metrics)
      val far = model.layout()
      val x = column * far.pitch + far.cell / 2
      val y = metrics.height * .5f
      val photo = far.at(x, model.scroll + y, false)
      val shape = model.layout(0).let { it.cellHeight(photo) / it.cell }
      model.pinchBegin(x, y, 600f)
      model.frame(FRAME)
      grasp(x, y)
      val name = "column $column at $place${if (metrics.rtl) " rtl" else ""}"
      for ((k, f) in listOf(.99f, .8f, .5f, .31f, .29f, .1f, .01f).withIndex()) {
        model.pinchTrack(x, y, spanAt(f), (k + 1) * 16L)
        model.frame(FRAME)
        assertEquals(f, model.zoom, .001f)
        val morph = grids().single { it.level == 1 }
        // One stretch for every row and column: the pinched photo's, from a square to its shape.
        assertEquals("$name at $f: stretched", 1 + (shape - 1) * GridModel.smooth(1 - f), morph.scaleY / morph.scale, .02f * shape)
        assertEquals(photo, morph.anchor)
        assertTrue("$name at $f: whole pictures", morph.whole)
        assertEquals("$name at $f: nothing lies under it", 1, model.drawnCount)
        val (px, py) = point(morph)
        assertEquals("$name at $f: down", y, py, .1f)
        assertEquals("$name at $f: across", x, px, morph.layout.cell * morph.scale)
      }
      model.pinchTrack(x, y, spanAt(0f), 200)
      model.frame(FRAME)
      assertEquals("$name: at one a row nothing but it", listOf(0), grids().map { it.level })
      val (_, after) = settle()
      assertEquals(0, model.settled)
      assertTrue("$name: $after px after the lift", after < .5f)
    }
  }

  @Test fun `from three a row each photo gives way to the next one inside its own frame, which only then takes that one's shape`() {
    for (headings in listOf(false, true)) for (rtl in listOf(false, true)) for (place in listOf(0f, .5f, 1f)) for (column in listOf(0, 1)) {
      model.resize(PHONE.copy(rtl = rtl))
      model.restyle(GridStyle(dayHeadings = headings))
      model.show(photos(6_000).shaped())
      model.snapTo(1)
      if (place > 0f) model.jumpTo((5_999 * place).toInt())
      model.frame(FRAME)
      val far = model.layout()
      val x = column * far.pitch + far.cell / 2
      val y = PHONE.height * .5f
      val photo = far.at(x, model.scroll + y, false)
      model.pinchBegin(x, y, 600f)
      model.frame(FRAME)
      val name = "column $column at $place${if (rtl) " rtl" else ""}${if (headings) " headings" else ""}"
      for ((k, f) in listOf(.6f, .31f, .29f, .2f, .13f, .1f, .05f, .002f).withIndex()) {
        model.pinchTrack(x, y, spanAt(f), (k + 1) * 16L)
        model.frame(FRAME)
        val morph = grids().single()
        val rows = morph.rows!!
        val shown = (0 until rows.count).sortedBy { rows.top[it] }
        assertTrue("$name at $f: rows", shown.isNotEmpty())
        for ((up, down) in shown.zipWithNext()) assertTrue("$name at $f: no frame reaches into the next", rows.top[up] + rows.tall[up] < rows.top[down])
        val fade = ((.3f - f) / .18f).coerceIn(0f, 1f)
        assertEquals("$name at $f: fade", fade, rows.fade, .002f)
        val held = shown.single { rows.photo[it] == photo }
        for (i in shown) {
          val from = shown.indexOf(i) - shown.indexOf(held)
          assertEquals("$name at $f: the photo that comes", photo + from, if (rows.photo[i] < 0) photo + from else rows.photo[i])
          if (f >= .12f && rows.section[i] >= 0) {
            val top = morph.originY + far.rowTop(rows.section[i], rows.row[i]) * morph.scaleY
            assertEquals("$name at $f: the frame stays while photos fade", top, rows.top[i].toDouble(), .1)
            assertEquals("$name at $f: its height too", far.cell * morph.scaleY, rows.tall[i], .1f)
          }
        }
        if (f > .01f) continue
        val before = shown.filter { rows.photo[it] >= 0 }.associate { rows.photo[it] to (rows.top[it] to rows.tall[it]) }
        model.pinchTrack(x, y, spanAt(0f), 400)
        model.frame(FRAME)
        val near = grids().single()
        assertEquals(0, near.level)
        for ((p, frame) in before) {
          assertEquals("$name: $p ends where one a row has it", near.originY + near.layout.top(p) * near.scaleY, frame.first.toDouble(), 12.0)
          assertEquals("$name: $p as tall", near.layout.cellHeight(p) * near.scaleY, frame.second, 12f)
        }
      }
      model.endZoom()
    }
  }

  @Test fun `in to one a row and back out, the photo stays under the fingers and goes into the block of columns they are on`() {
    for ((across, column) in listOf(.15f to 0, .5f to 1, .85f to 2)) {
      startShaped(1, .5f)
      val x = PHONE.width * across
      val y = PHONE.height * .5f
      val photo = model.layout().at(x, model.scroll + y, false)
      val ratio = model.layout(0).pitch / model.layout().pitch
      val inward = pinch(600, 200) { f -> Pose(x, y, 600f * (1 + (ratio - 1) * f)) }
      assertTrue("in at $across: ${inward.errorY}", inward.errorY < .1f)
      settle()
      assertEquals(0, model.settled)
      assertEquals(photo, model.layout().at(x, model.scroll + y, false))
      val outward = pinch(600, 200) { f -> Pose(x, y, 600f * (1 + (1 / ratio - 1) * f)) }
      assertTrue("out at $across: ${outward.errorY}", outward.errorY < .1f)
      val (_, after) = settle()
      assertEquals(1, model.settled)
      assertEquals("out at $across", column, model.layout().visual(photo))
      assertTrue("out at $across: $after px after the lift", after < .5f)
    }
  }

  @Test fun `stretching at the very top, the edge above the photos stays where it is`() {
    startShaped(1, 0f)
    val top = model.headEnd
    val x = PHONE.width * .5f
    val y = top + model.layout().pitch * 1.4f
    model.pinchBegin(x, y, 600f)
    for (k in 1..40) {
      model.pinchTrack(x, y, spanAt(1 - k / 40f), k * 16L)
      model.frame(FRAME)
      assertTrue("${model.zoom}: the edge came away by ${model.edge - top}", model.edge <= top + .01f)
    }
    settle0()
    assertEquals(0, model.settled)
  }

  @Test fun `stretching with reduced motion, letting go ends it at once`() {
    reduced = true
    startShaped(1, .5f)
    model.pinchBegin(500f, 1200f, 600f)
    model.pinchTrack(500f, 1200f, spanAt(.4f), 16)
    model.frame(FRAME)
    assertTrue(grids().any { it.scaleY != it.scale })
    model.pinchEnd(400, false)
    assertFalse(model.isZooming)
    model.frame(FRAME)
    assertEquals(listOf(1f), grids().map { it.scaleY / it.scale })
  }

  // ---- past one a row

  @Test fun `past one a row the fingers zoom into the photo, four times at most, and let go it springs back in a quarter of a second`() {
    for (metrics in listOf(PHONE, PHONE.copy(rtl = true), TABLET)) {
      start(0, .5f, metrics)
      ticks.clear()
      val x = metrics.width * .3f
      val y = metrics.height * .5f
      model.pinchBegin(x, y, 400f)
      model.frame(FRAME)
      grasp(x, y)
      var most = 0f
      var t = 0L
      for (k in 1..60) {
        t += 16
        model.pinchTrack(x, y, 400f * (1 + 5 * k / 60f), t)
        model.frame(FRAME)
        most = max(most, shown().scale)
        assertEquals(0f, model.zoom, 0f)
        val (px, py) = point(shown())
        assertEquals("across", x, px, .5f)
        assertEquals("down", y, py, .5f)
      }
      assertEquals(4f, most, .01f)
      // Coming back, it shrinks at once.
      t += 16
      model.pinchTrack(x, y, 2400f * .9f, t)
      model.frame(FRAME)
      assertEquals(3.6f, shown().scale, .02f)
      t += 200
      model.pinchTrack(x, y, 2400f * .9f, t)
      model.pinchEnd(t, false)
      var seconds = 0f
      while (model.frame(FRAME)) {
        seconds += FRAME
        assertEquals("it does not swing", 0f, model.zoom, 0f)
        assertTrue(seconds < 2f)
      }
      assertEquals(.26f, seconds, .05f)
      assertEquals(0, model.settled)
      assertEquals(1f, shown().scale, 0f)
      assertEquals(0f, shown().originX, 0f)
      assertTrue("no tick past one a row: $ticks", ticks.isEmpty())
    }
  }

  @Test fun `past one a row with reduced motion, letting go ends it at once`() {
    reduced = true
    start(0, .5f)
    model.pinchBegin(500f, 1200f, 400f)
    model.pinchTrack(500f, 1200f, 1200f, 16)
    model.frame(FRAME)
    assertEquals(3f, shown().scale, .01f)
    model.pinchEnd(400, false)
    assertFalse(model.isZooming)
    model.frame(FRAME)
    assertEquals(1f, shown().scale, 0f)
  }

  @Test fun `it settles at most one level away, however fast`() {
    start(2, .5f)
    val x = 500f
    model.pinchBegin(x, 1000f, 900f)
    var t = 0L
    for (k in 1..4) {
      t += 16
      model.pinchTrack(x, 1000f, 900f - 40f * k, t)
      model.frame(FRAME)
    }
    val zoom = model.zoom
    model.pinchEnd(t, false)
    repeat(200) { model.frame(FRAME) }
    assertTrue(zoom in 2f..3f)
    assertEquals(3, model.settled)
  }

  @Test fun `fingers that stood still before they lifted throw nothing`() {
    start(2, .5f)
    pinch(200, hold = 600, line(.5f, .5f, 1f, .93f))
    settle()
    assertEquals(2, model.settled)
  }

  @Test fun `a cancelled pinch settles at the nearest level`() {
    start(3, .5f)
    pinch(350, 0, line(.4f, .5f, 1f, .8f))
    settle(cancelled = true)
    assertEquals(3, model.settled)
  }

  @Test fun `fingers that jump past a level still leave the one that is shown in a fade`() {
    start(2, .5f)
    model.pinchBegin(500f, 1200f, 900f)
    model.pinchTrack(500f, 1200f, 900f * model.layout(4).pitch / model.layout(2).pitch, 16)
    model.frame(FRAME)
    var alpha = 0f
    for (i in 0 until model.drawnCount) model.drawn[i].let { if (it.level == 2) alpha = it.alpha }
    assertTrue("it was cut off", alpha > .8f)
  }

  @Test fun `one tick per level, also on the way`() {
    start(2, .5f)
    pinch(900, 0, line(.5f, .5f, 1f, .25f))
    settle()
    assertEquals((3..model.settled).toList(), ticks)
  }

  @Test fun `past the last level it gives a little`() {
    start(Levels.last, .5f)
    pinch(600, 0, line(.5f, .5f, 1f, .2f))
    assertTrue("${model.zoom}", model.zoom in Levels.last + .01f..Levels.last + .17f)
    settle()
    assertEquals(Levels.last, model.settled)
  }

  @Test fun `the other level waits for its pictures, half a second at most, and then takes a fade`() {
    ready = { it.level != 3 }
    start(2, .5f)
    model.pinchBegin(500f, 1200f, 900f)
    var t = 0f
    var swapped = -1f
    var done = -1f
    val step = model.layout(3).pitch / model.layout(2).pitch
    while (t < 2f) {
      t += FRAME
      model.pinchTrack(500f, 1200f, 900f * step.pow(.9f), (t * 1000).toLong())
      model.frame(FRAME)
      if (swapped < 0 && model.blended > 0f) swapped = t
      if (done < 0 && model.blended == 1f) done = t
    }
    assertEquals(.5f, swapped, .05f)
    assertEquals(.24f, done - swapped, .04f)
  }

  @Test fun `caught on its way it goes on from there`() {
    start(2, .5f)
    pinch(300, 0, line(.5f, .5f, 1f, .6f))
    model.pinchEnd(time, false)
    repeat(4) { model.frame(FRAME) }
    assertTrue(model.isZooming)
    val grid = shown()
    grasp(400f, 900f)
    val before = point(grid)
    val zoom = model.zoom
    model.pinchBegin(400f, 900f, 700f)
    model.pinchTrack(400f, 900f, 700f, 5000)
    model.frame(FRAME)
    // The same grid: the fade between the two goes on, and away from the row under the first fingers they hold other photos.
    val after = point((0 until model.drawnCount).map { model.drawn[it] }.first { it.level == grid.level && it.isMain })
    assertEquals(zoom, model.zoom, .01f)
    assertEquals(before.first, after.first, 1f)
    assertEquals(before.second, after.second, 1f)
  }

  @Test fun `one finger moves the list on while it settles`() {
    start(2, .5f)
    pinch(300, 0, line(.5f, .5f, 1f, .6f))
    model.pinchEnd(time, false)
    model.frame(FRAME)
    val before = point(shown()).second
    model.carry(-90f)
    model.frame(0f)
    assertEquals(before - 90f, point(shown()).second, 3f)
    repeat(200) { model.frame(FRAME) }
    assertFalse(model.isZooming)
  }

  @Test fun `with reduced motion fingers are followed and letting go ends it`() {
    reduced = true
    start(2, .5f)
    val seen = pinch(600, 0, line(.55f, .5f, 1f, .6f))
    assertTrue(seen.errorY < .1f)
    model.pinchEnd(time, false)
    assertFalse(model.isZooming)
  }

  @Test fun `a menu zooms around the middle without fingers`() {
    start(2, .5f)
    model.zoomTo(4)
    repeat(200) { model.frame(FRAME) }
    assertEquals(4, model.settled)
    assertFalse(model.isZooming)
  }

  @Test fun `at the top a pinch above the photos leaves the edge where it is`() {
    start(2, 0f)
    val top = model.headEnd
    pinch(700, 0) { f -> Pose(500f, top - 60f, 600f - 250f * f) }
    assertEquals(top, model.edge, .1f)
    settle()
    assertEquals(0.0, model.scroll, 0.0)
    assertEquals(0, model.layout().lead)
  }

  @Test fun `day headings zoom too, and stay under the fingers`() {
    start(1, .5f, headings = true)
    val seen = pinch(600, 0, line(.4f, .5f, 1f, .7f))
    assertTrue(seen.frames > 5)
    settle()
    assertEquals(Arrangement.Headings, model.layout().arrangement)
  }

  @Test fun `a pinch out near the top shows no half first row`() {
    // Started a little below the top, the rows shrinking bring the top on screen: its first row starts at the edge at every step,
    // never part-way across with the grid straightening it once the fingers lift, everything moving (iOS 8b1a5fea921).
    val hits = mutableListOf<String>()
    for (to in listOf(3, 4)) for (rows in listOf(1, 2, 4, 6, 10)) for (x in listOf(.1f, .5f, .9f)) {
      start(2, 0f)
      model.scrollTo(rows * model.layout().pitch.toDouble())
      model.frame(FRAME)
      val ratio = model.layout(to).pitch / model.layout().pitch
      val fx = model.metrics.width * x
      val fy = model.metrics.height * .45f
      model.pinchBegin(fx, fy, 600f)
      model.frame(FRAME)
      for (f in 1..60) {
        model.pinchTrack(fx, fy, 600f * (1 + (ratio - 1) * f / 60f), f * 16L)
        model.frame(FRAME)
        val half = (0 until model.drawnCount).map { model.drawn[it] }.firstOrNull { grid ->
          grid.alpha >= .02f && grid.layout.isFlow && grid.originY + (grid.layout.first + grid.layout.pitch) * grid.scaleY > 0 &&
            grid.layout.left(0) > 1f
        }
        if (half != null) {
          hits += "from 2, ${rows} rows down, to $to at x ${fx.toInt()}: level ${half.level} starts ${half.layout.left(0).toInt()} px across"
          break
        }
      }
      settle0()
    }
    assertEquals(emptyList<String>(), hits)
  }

  @Test fun `a level that started part-way straightens when its first row is seen`() {
    start(2, .0005f)
    model.scrollTo(model.scroll + 400)
    pinch(700, 0, line(.8f, .6f, 1f, .6f))
    settle()
    repeat(60) { model.frame(FRAME) }
    if (model.layout().lead == 0) return
    model.scrollTo(0.0)
    assertTrue(model.straighten())
    assertEquals(0, model.layout().lead)
    assertTrue(model.isFading)
  }

  // ---- the list changes

  private fun onScreen(): Map<Long, Pair<Float, Float>> {
    val layout = model.layout()
    val out = HashMap<Long, Pair<Float, Float>>()
    for (i in layout.at(0f, model.scroll + 300, false)..layout.at(1079f, model.scroll + 2000, false)) {
      out[model.snapshot!!.keyLow(i)] = layout.left(i) to (layout.top(i) - model.scroll).toFloat()
    }
    return out
  }

  private fun without(from: Set<Long>) = photos(20_000).let { old ->
    val kept = (0 until old.size).filter { old.keyLow(it) !in from }
    snapshotOf(LongArray(kept.size) { old.keyLow(kept[it]) }) { old.days[kept[it]] }
  }

  @Test fun `new photos above move nothing that is on screen`() {
    for (level in 0..4) {
      start(level, .5f, size = 20_000)
      model.scrollTo(model.scroll + 37.3)
      val before = onScreen()
      val old = model.snapshot!!
      val more = LongArray(7) { 100_000L + it }
      model.swap(snapshotOf(more + LongArray(old.size) { old.keyLow(it) }) { if (it < 7) old.days[0] + 1 else old.days[it - 7] })
      val after = onScreen()
      for ((key, place) in before) {
        val now = after[key] ?: continue
        assertEquals("level $level x", place.first, now.first, .6f)
        assertEquals("level $level y", place.second, now.second, .6f)
      }
      assertTrue(after.keys.containsAll(before.keys.drop(0).filter { it in after }))
    }
  }

  @Test fun `at the very top new photos come in from the top`() {
    start(2, 0f, size = 20_000)
    val old = model.snapshot!!
    model.swap(snapshotOf(longArrayOf(100_000L) + LongArray(old.size) { old.keyLow(it) }) { if (it == 0) old.days[0] else old.days[it - 1] })
    assertEquals(0.0, model.scroll, 0.0)
  }

  @Test fun `when the photo below the header goes, what moved into its place is there`() {
    start(2, .5f, size = 20_000)
    val layout = model.layout()
    val position = layout.at(0f, model.scroll + PHONE.readFrom, false)
    val y = layout.top(position) - model.scroll
    val next = model.snapshot!!.keyLow(position + 1)
    model.swap(without(setOf(model.snapshot!!.keyLow(position))))
    val now = (0 until model.size).first { model.snapshot!!.keyLow(it) == next }
    assertEquals(y, model.layout().top(now) - model.scroll, .6)
  }

  @Test fun `a photo that another row stands for now keeps its place`() {
    start(2, .5f, size = 20_000)
    val old = model.snapshot!!
    val layout = model.layout()
    val position = layout.at(0f, model.scroll + PHONE.readFrom, false)
    val y = layout.top(position) - model.scroll
    val keys = LongArray(old.size) { if (it == position) 999_999L else old.keyLow(it) }
    model.swap(snapshotOf(keys, successors = RowSuccessors(longArrayOf(old.keyLow(position)), longArrayOf(999_999L))) { old.days[it] })
    assertEquals(y, model.layout().top(position) - model.scroll, .6)
  }

  @Test fun `a list that empties and fills again does not fall over`() {
    start(2, .5f, size = 2000)
    model.swap(snapshotOf(LongArray(0)) { 0 })
    assertFalse(model.frame(FRAME))
    assertEquals(0, model.drawnCount)
    assertNull(model.anchor())
    model.swap(photos(300))
    model.frame(FRAME)
    assertEquals(1, model.drawnCount)
  }

  @Test fun `rotating keeps the photo a third of the way down`() {
    start(2, .5f, size = 20_000)
    val position = model.layout().at(0f, model.scroll + PHONE.height / 3.0, false)
    model.resize(PHONE.copy(width = 2400, height = 1080))
    val y = model.layout().top(position) - model.scroll
    assertEquals(360.0, y + model.layout().cell / 2, model.layout().pitch.toDouble())
  }

  @Test fun `a header that changes its height moves no photo`() {
    start(2, .5f, size = 20_000)
    val before = onScreen()
    model.resize(PHONE.copy(head = 500f))
    for ((key, place) in onScreen()) before[key]?.let { assertEquals(place.second, it.second, .6f) }
  }

  @Test fun `it comes back to its place after the process was killed`() {
    start(3, .5f, size = 20_000)
    model.scrollTo(model.scroll + 55.0)
    val anchor = model.anchor()!!
    val position = model.layout().at(0f, model.scroll + PHONE.readFrom, false)
    val y = model.layout().top(position) - model.scroll
    val other = GridModel()
    other.resize(PHONE)
    other.snapTo(3)
    other.show(photos(20_000), anchor)
    assertEquals(y, other.layout().top(position) - other.scroll, 1.0)
  }

  @Test fun `switching headings on and off keeps the photo`() {
    start(2, .5f, size = 20_000)
    val position = model.layout().at(0f, model.scroll + PHONE.readFrom, false)
    val y = model.layout().top(position) - model.scroll
    model.restyle(GridStyle(dayHeadings = true))
    assertEquals(y, model.layout().top(position) - model.scroll, .6)
    assertNotEquals(Arrangement.Flow, model.layout().arrangement)
  }

  @Test fun `a jump puts the photo under the header, and says it is the one read`() {
    start(2, .5f, size = 20_000)
    model.jumpTo(7777)
    assertEquals(7777, model.topPosition())
    assertEquals(PHONE.topInset + 92 * PHONE.dp, (model.layout().top(7777) - model.scroll).toFloat(), .6f)
    model.jumpTo(0)
    assertEquals(0.0, model.scroll, 0.0)
  }

  @Test fun `revealing scrolls only to what cannot be seen`() {
    start(2, .5f, size = 20_000)
    val seen = model.layout().at(0f, model.scroll + 1200, false)
    assertFalse(model.reveal(seen))
    assertTrue(model.reveal(10))
    assertEquals(model.metrics.height * .4, model.layout().top(10) - model.scroll, 700.0)
  }

  @Test fun `an empty view, one photo and two hundred thousand are all fine`() {
    for (size in listOf(0, 1, 2, 200_000)) for (metrics in listOf(GridMetrics(0, 0, 2f), PHONE)) {
      model.resize(metrics)
      model.show(photos(size))
      for (level in 0..Levels.last) {
        model.snapTo(level)
        model.pinchBegin(100f, 100f, 300f)
        model.pinchTrack(100f, 100f, 100f, 10)
        model.frame(FRAME)
        model.endZoom()
        model.frame(FRAME)
        model.scrollTo(1e9)
        model.jumpTo(size - 1)
        model.frame(FRAME)
        model.swap(photos(max(0, size - 1)))
        model.swap(photos(size))
      }
    }
  }

  private companion object {
    const val FRAME = 1 / 60f
  }
}
