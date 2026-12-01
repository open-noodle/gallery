package de.opennoodle.gallery.bench.host

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import de.opennoodle.gallery.bench.probe.DrawMeter
import de.opennoodle.gallery.bench.probe.ScrubHandle
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Ways to make the sample worse on purpose, to prove that the gate notices. */
enum class Slow { None, Busy, Textures }

/**
 * The prototype's grid reduced to what costs frames: six levels, pages of one bitmap per block on the dense ones, two
 * cross-faded layouts while pinching, a scrubber, selection, and a photo that flies open. Content is prepared before
 * drawing; drawing only draws.
 */
@SuppressLint("ClickableViewAccessibility", "ViewConstructor")
class GridView(context: Context, private val photos: Photos, private val days: IntArray, private val slow: Slow) : View(context) {
  val meter = DrawMeter()

  private val dp = resources.displayMetrics.density
  private var levels: Array<Grid> = emptyArray()
  private val pages = Pages(photos, ::postInvalidateOnAnimation)
  private val thumbs = Thumbs(photos, days.size, ::postInvalidateOnAnimation)
  private val wantedPages = ArrayList<Page>()
  private var pagesOnScreen = 0
  private var firstSeen = 0
  private var lastSeen = 0

  var level = DAYS
    private set
  private var zoom = DAYS.toFloat()
  private var scroll = 0.0
  private var zooming = false
  private var anchor = 0
  private var anchorY = 0f

  private var drawnScroll = 0.0
  private var drawnAt = 0L
  private var pace = 0f
  private var fast = false
  private var frame = 0
  private var moving = false

  private val selected = BooleanArray(days.size)
  private var selecting = 0

  /** The open photo, and how far it has flown: 0 in its cell, 1 filling the screen. */
  private var opened = -1
  private var flight = 0f
  private var flightFrom = 0f
  private var flightTo = 0f
  private var flightAt = 0L
  private var backProgress = 0f

  private val fill = Paint()
  private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.DKGRAY
    textSize = 15 * dp
  }
  private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val tinyPaint = Paint().apply { isFilterBitmap = false }
  private val rect = RectF()
  private val src = Rect()
  private val drawing = { draws() }
  private var canvas: Canvas? = null

  val back = object : OnBackPressedCallback(false) {
    override fun handleOnBackStarted(backEvent: BackEventCompat) = handleOnBackProgressed(backEvent)

    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
      backProgress = backEvent.progress
      invalidate()
    }

    override fun handleOnBackCancelled() {
      backProgress = 0f
      invalidate()
    }

    override fun handleOnBackPressed() {
      isEnabled = false
      fly(0f)
    }
  }

  val filled get() = if (paged(level)) pages.ready else (firstSeen..lastSeen).all { thumbs.best(it) != null }

  val handle = object : ScrubHandle {
    override val x get() = width - 18 * dp
    override val top get() = 80 * dp
    override val bottom get() = height - 80 * dp
    override val y get() = (top + (bottom - top) * (scroll / maxScroll())).toFloat()
  }

  init {
    setBackgroundColor(Color.WHITE)
  }

  /** Scrolled to the top, large cells, nothing selected or open. */
  fun reset() {
    scroller.forceFinished(true)
    level = DAYS
    zoom = DAYS.toFloat()
    zooming = false
    scroll = 0.0
    opened = -1
    back.isEnabled = false
    selected.fill(false)
    invalidate()
  }

  fun clearSelection() {
    selected.fill(false)
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    levels = Grid.columns(w / dp).mapIndexed { l, columns ->
      Grid(days, Grid.spans[l], w, columns, 2 * dp, HEADERS_DP[l] * dp, 60 * dp)
    }.toTypedArray()
  }

  fun close() {
    pages.close()
    thumbs.close()
  }

  // ---- position ---------------------------------------------------------------------------------

  private fun maxScroll() = max(1.0, levels[level].height - height)

  private fun scrollTo(y: Double) {
    scroll = y.coerceIn(0.0, maxScroll())
    postInvalidateOnAnimation()
  }

  private fun pitchAt(z: Float): Float {
    val a = floor(z).toInt().coerceIn(0, levels.size - 1)
    val b = min(levels.size - 1, a + 1)
    val f = z - a
    return (levels[a].pitch.toDouble() * Math.pow((levels[b].pitch / levels[a].pitch).toDouble(), f.toDouble())).toFloat()
  }

  private fun zoomAt(pitch: Float): Float {
    for (a in 0 until levels.size - 1) {
      if (pitch >= levels[a + 1].pitch) {
        return a + (ln(levels[a].pitch / pitch) / ln(levels[a].pitch / levels[a + 1].pitch)).coerceIn(0f, 1f)
      }
    }
    return levels.size - 1f
  }

  private fun settle() {
    zooming = false
    level = zoom.roundToInt()
    zoom = level.toFloat()
    val g = levels[level]
    scroll = (g.top(anchor) + g.cell / 2 - anchorY).coerceIn(0.0, maxScroll())
    invalidate()
  }

  // ---- touch ------------------------------------------------------------------------------------

  private enum class Mode { None, Down, Scroll, Scrub, Pinch, Select }

  private var mode = Mode.None
  private val scroller = OverScroller(context)
  private val slop = ViewConfiguration.get(context).scaledTouchSlop
  private var velocity: VelocityTracker? = null
  private var downX = 0f
  private var downY = 0f
  private var lastY = 0f
  private var pinchSpan = 0f
  private var pinchPitch = 0f
  private var zoomFrom = 0f
  private var zoomTo = 0f
  private var zoomAt = 0L
  private val longPress = Runnable {
    if (mode == Mode.Down) {
      mode = Mode.Select
      selecting = cellAt(downX, downY)
      select(selecting)
    }
  }

  private fun cellAt(x: Float, y: Float) = levels[level].at(x, scroll + y)

  private fun select(to: Int) {
    for (i in min(selecting, to)..max(selecting, to)) selected[i] = true
    invalidate()
  }

  override fun onTouchEvent(e: MotionEvent): Boolean {
    (velocity ?: VelocityTracker.obtain().also { velocity = it }).addMovement(e)
    when (e.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        scroller.forceFinished(true)
        if (zooming) settle()
        downX = e.x
        downY = e.y
        lastY = e.y
        mode = if (e.x > width - 40 * dp && abs(e.y - handle.y) < 30 * dp) Mode.Scrub else Mode.Down
        if (mode == Mode.Down) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
      }
      MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && opened < 0) startPinch(e)
      MotionEvent.ACTION_MOVE -> move(e)
      MotionEvent.ACTION_POINTER_UP -> if (mode == Mode.Pinch) endPinch()
      MotionEvent.ACTION_UP -> up()
      MotionEvent.ACTION_CANCEL -> end()
    }
    return true
  }

  private fun startPinch(e: MotionEvent) {
    removeCallbacks(longPress)
    mode = Mode.Pinch
    pinchSpan = max(1f, span(e))
    pinchPitch = pitchAt(zoom)
    anchorY = (e.getY(0) + e.getY(1)) / 2
    anchor = cellAt((e.getX(0) + e.getX(1)) / 2, anchorY)
    val g = levels[level]
    anchorY = (g.top(anchor) + g.cell / 2 - scroll).toFloat()
    zooming = true
  }

  private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

  private fun move(e: MotionEvent) {
    when (mode) {
      Mode.Down -> if (abs(e.y - lastY) > slop) {
        removeCallbacks(longPress)
        mode = Mode.Scroll
        lastY = e.y
      }
      Mode.Scroll -> {
        scrollTo(scroll + lastY - e.y)
        lastY = e.y
      }
      Mode.Scrub -> scrollTo(maxScroll() * ((e.y - handle.top) / (handle.bottom - handle.top)).coerceIn(0f, 1f))
      Mode.Pinch -> if (e.pointerCount >= 2) {
        zoom = zoomAt(pinchPitch * span(e) / pinchSpan)
        zoomTo = zoom
        postInvalidateOnAnimation()
      }
      Mode.Select -> select(cellAt(e.x, e.y))
      Mode.None -> Unit
    }
  }

  private fun endPinch() {
    mode = Mode.None
    zoomFrom = zoom
    zoomTo = zoom.roundToInt().toFloat()
    zoomAt = SystemClock.uptimeMillis()
    postInvalidateOnAnimation()
  }

  private fun up() {
    val v = velocity
    if (mode == Mode.Scroll && v != null) {
      v.computeCurrentVelocity(1000, 22_000f)
      scroller.forceFinished(true)
      // Fling relative to zero: the content is taller than an Int of pixels holds precisely.
      flung = 0
      scroller.fling(0, 0, 0, -v.yVelocity.roundToInt(), 0, 0, -1_000_000_000, 1_000_000_000)
      postInvalidateOnAnimation()
    } else if (mode == Mode.Down && opened < 0) {
      open(cellAt(downX, downY))
    }
    end()
  }

  private var flung = 0

  private fun end() {
    removeCallbacks(longPress)
    velocity?.recycle()
    velocity = null
    mode = Mode.None
  }

  private fun open(i: Int) {
    opened = i
    flight = 0f
    back.isEnabled = true
    fly(1f)
  }

  private fun fly(to: Float) {
    // From where the back gesture left it, not from its end.
    flightFrom = shownFlight()
    flight = flightFrom
    backProgress = 0f
    flightTo = to
    flightAt = SystemClock.uptimeMillis()
    postInvalidateOnAnimation()
  }

  private fun shownFlight() = flight * (1 - .25f * backProgress)

  // ---- one frame --------------------------------------------------------------------------------

  override fun computeScroll() {
    if (levels.isEmpty()) return
    val now = SystemClock.uptimeMillis()
    moving = false
    if (scroller.computeScrollOffset()) {
      val y = scroller.currY
      scroll = (scroll + y - flung).coerceIn(0.0, maxScroll())
      flung = y
      if (scroll == 0.0 || scroll == maxScroll()) scroller.forceFinished(true)
      moving = true
    }
    if (zooming && mode != Mode.Pinch) {
      val t = ((now - zoomAt) / 260f).coerceIn(0f, 1f)
      zoom = zoomFrom + (zoomTo - zoomFrom) * smooth(t)
      if (t == 1f) settle() else moving = true
    }
    if (opened >= 0 && flight != flightTo) {
      val t = ((now - flightAt) / 300f).coerceIn(0f, 1f)
      flight = if (t == 1f) flightTo else flightFrom + (flightTo - flightFrom) * smooth(t)
      if (flight == 0f) opened = -1 else if (t < 1f) moving = true
    }
    prepare(now)
  }

  private fun smooth(t: Float) = t * t * (3 - 2 * t)

  /** Asks for what is on screen and takes what has arrived. Objects are made here, never while drawing. */
  private fun prepare(now: Long) {
    val dt = (now - drawnAt).coerceIn(4, 100) / 1000f
    // Screens per second. Above a few, nobody can read the photos, so nothing is worth loading yet.
    val speed = if (zooming) 0f else (abs(scroll - drawnScroll) / height / dt).toFloat()
    pace = max(speed, pace * .6f)
    fast = pace > 5f
    drawnScroll = scroll
    drawnAt = now
    frame++
    thumbs.drain(24)
    wantedPages.clear()
    firstSeen = Int.MAX_VALUE
    lastSeen = -1
    if (zooming) {
      val a = floor(zoom).toInt().coerceIn(0, levels.size - 1)
      val b = min(levels.size - 1, a + 1)
      need(a, scaled(a), offset(a))
      if (b != a) need(b, scaled(b), offset(b))
      pagesOnScreen = wantedPages.size
    } else {
      need(level, 1f, -scroll)
      pagesOnScreen = wantedPages.size
      if (!fast && paged(level)) {
        need(level, 1f, -scroll - 256 * dp)
        need(level, 1f, -scroll + 256 * dp)
      }
    }
    for (k in wantedPages.indices) {
      val p = wantedPages[k]
      pages.refresh(p, now)
      if (p.shown != null && now - p.born < Pages.FADE || p.before != null || p.fresh != null) moving = true
    }
    pages.want(wantedPages, pagesOnScreen, fast, 8L * width * height * 4, now)
    val g = levels[if (zooming) zoom.roundToInt() else level]
    if (lastSeen >= 0 && !fast) thumbs.want(firstSeen, lastSeen, thumbs.tier(g.cell))
    if (fast) moving = true
    if (moving) postInvalidateOnAnimation()
  }

  private fun scaled(l: Int) = pitchAt(zoom) / levels[l].pitch

  private fun offset(l: Int) = anchorY - (levels[l].top(anchor) + levels[l].cell / 2) * scaled(l)

  private fun paged(l: Int) = l >= PAGED && slow != Slow.Textures

  private fun need(l: Int, s: Float, oy: Double) {
    val g = levels[l]
    val lo = -oy / s
    val hi = (height - oy) / s
    var sec = g.sectionAt(lo)
    while (sec < g.sections && g.cellsTop(sec) - g.header < hi) {
      val top = g.cellsTop(sec)
      val r0 = max(0, ((lo - top) / g.pitch).toInt())
      val r1 = min(g.rows(sec) - 1, ((hi - top) / g.pitch).toInt())
      if (hi > top && r1 >= r0) {
        if (paged(l)) {
          val n = pages.rowsPerPage(g)
          for (block in r0 / n..r1 / n) pages.get(g, l, sec, block).let { if (it !in wantedPages) wantedPages.add(it) }
        } else {
          firstSeen = min(firstSeen, g.start(sec) + r0 * g.cols)
          lastSeen = max(lastSeen, min(g.end(sec), g.start(sec) + (r1 + 1) * g.cols) - 1)
        }
      }
      sec++
    }
  }

  override fun onDraw(canvas: Canvas) {
    this.canvas = canvas
    meter.draw(drawing)
    this.canvas = null
  }

  private fun draws() {
    val c = canvas ?: return
    if (levels.isEmpty()) return
    if (slow == Slow.Busy && frame % 10 == 0) {
      val until = System.nanoTime() + 12_000_000
      @Suppress("ControlFlowWithEmptyBody")
      while (System.nanoTime() < until) {}
    }
    if (zooming) {
      // Two layouts, both scaled so the pinched cell has the same size and place in each, cross-faded.
      val a = floor(zoom).toInt().coerceIn(0, levels.size - 1)
      val b = min(levels.size - 1, a + 1)
      val f = zoom - a
      val ax = levels[a].left(anchor) + levels[a].cell / 2
      val bx = levels[b].left(anchor) + levels[b].cell / 2
      val px = ax + (bx - ax) * f
      if (b != a && f > .001f) drawGrid(c, b, scaled(b), px - bx * scaled(b), offset(b), 1f)
      drawGrid(c, a, scaled(a), px - ax * scaled(a), offset(a), 1 - smooth(f))
    } else {
      drawGrid(c, level, 1f, 0f, -scroll, 1f)
      fill.color = Color.GRAY
      c.drawRoundRect(width - 26 * dp, handle.y - 24 * dp, width - 10 * dp, handle.y + 24 * dp, 8 * dp, 8 * dp, fill)
    }
    if (opened >= 0) drawOpened(c)
  }

  private fun drawGrid(c: Canvas, l: Int, s: Float, ox: Float, oy: Double, alpha: Float) {
    if (alpha < .004f) return
    val g = levels[l]
    val lo = -oy / s
    val hi = (height - oy) / s
    val step = g.pitch * s
    val size = g.cell * s
    val colA = floor(-ox / step).toInt()
    val colB = floor((width - ox - .5f) / step).toInt()
    var sec = g.sectionAt(lo)
    while (sec < g.sections && g.cellsTop(sec) - g.header < hi) {
      val top = g.cellsTop(sec)
      val y0 = oy + top * s
      text.alpha = (255 * alpha).toInt()
      c.drawText(HEADERS[sec % HEADERS.size], 12 * dp, (y0 - 14 * dp * s).toFloat(), text)
      val r0 = max(0, ((lo - top) / g.pitch).toInt())
      val r1 = min(g.rows(sec) - 1, ((hi - top) / g.pitch).toInt())
      if (hi > top && r1 >= r0) {
        if (paged(l)) {
          val n = pages.rowsPerPage(g)
          for (block in r0 / n..r1 / n) {
            pages.peek(g, l, sec, block)?.let { drawPage(c, it, ox, (y0 + block * n * g.pitch.toDouble() * s), s, alpha) }
          }
        } else {
          val start = g.start(sec)
          val end = g.end(sec)
          for (row in r0..r1) {
            val y = (y0 + row * g.pitch.toDouble() * s).toFloat()
            for (col in colA..colB) {
              val i = start + row * g.cols + col
              if (i in start until end) drawCell(c, i, ox + col * step, y, size, alpha)
            }
          }
        }
      }
      sec++
    }
  }

  private fun drawPage(c: Canvas, p: Page, x: Float, yExact: Double, s: Float, alpha: Float) {
    // Whole pixels when at rest, so the bitmap is copied, not resampled.
    val y = if (s == 1f) Math.round(yExact).toFloat() else yExact.toFloat()
    val t = if (p.shown == null) 0f else smooth(((drawnAt - p.born) / Pages.FADE.toFloat()).coerceIn(0f, 1f))
    if (t < 1f) {
      val b = p.before
      if (b != null) {
        drawBitmap(c, b, x, y, s, alpha)
      } else {
        tinyPaint.alpha = (255 * alpha).toInt()
        rect.set(x, y, x + p.grid.cols * p.grid.pitch * s, y + p.rows * p.grid.pitch * s)
        c.drawBitmap(p.tiny, null, rect, tinyPaint)
      }
    }
    p.shown?.let { drawBitmap(c, it, x, y, s, alpha * t) }
    for (i in p.first until p.until) if (selected[i]) {
      val k = i - p.first
      val cx = x + (k % p.grid.cols) * p.grid.pitch * s
      val cy = y + (k / p.grid.cols) * p.grid.pitch * s
      fill.color = SELECTED
      c.drawRect(cx, cy, cx + p.grid.cell * s, cy + p.grid.cell * s, fill)
    }
  }

  private fun drawBitmap(c: Canvas, b: Bitmap, x: Float, y: Float, s: Float, alpha: Float) {
    pagePaint.alpha = (255 * alpha).toInt()
    if (s == 1f) {
      c.drawBitmap(b, x, y, pagePaint)
    } else {
      rect.set(x, y, x + b.width * s, y + b.height * s)
      c.drawBitmap(b, null, rect, pagePaint)
    }
  }

  private fun drawCell(c: Canvas, i: Int, x: Float, y: Float, size: Float, alpha: Float) {
    val t = thumbs.best(i)
    if (t == null) {
      fill.color = photos.color(i)
      fill.alpha = (255 * alpha).toInt()
      c.drawRect(x, y, x + size, y + size, fill)
    } else {
      val s = size / t.side
      val r = if (size > 60 * dp) 10 * dp / s else 0f
      c.save()
      c.translate(x, y)
      c.scale(s, s)
      t.paint.alpha = (255 * alpha).toInt()
      c.drawRoundRect(0f, 0f, t.side, t.side, r, r, t.paint)
      c.restore()
    }
    if (selected[i]) {
      fill.color = SELECTED
      c.drawRect(x, y, x + size, y + size, fill)
    }
  }

  private fun drawOpened(c: Canvas) {
    val t = shownFlight()
    val g = levels[level]
    fill.color = Color.BLACK
    fill.alpha = (255 * t).toInt()
    c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
    val b = thumbs.best(opened)?.bitmap ?: return
    val x = g.left(opened)
    val y = (g.top(opened) - scroll).toFloat()
    val w = width.toFloat()
    val h = w * b.height / b.width
    val top = (height - h) / 2
    rect.set(x * (1 - t), y + (top - y) * t, x + g.cell + (w - x - g.cell) * t, y + g.cell + (top + h - y - g.cell) * t)
    // The crop opens as it flies.
    val side = min(b.width, b.height)
    val cw = ((b.width - side) / 2 * (1 - t)).toInt()
    val ch = ((b.height - side) / 2 * (1 - t)).toInt()
    src.set(cw, ch, b.width - cw, b.height - ch)
    pagePaint.alpha = 255
    c.drawBitmap(b, src, rect, pagePaint)
  }

  private companion object {
    const val DAYS = 2
    const val PAGED = 3
    val HEADERS_DP = intArrayOf(58, 58, 58, 64, 64, 92)
    val SELECTED = Color.argb(110, 40, 90, 220)
    val HEADERS = Array(31) { "Section ${it + 1}" }
  }
}
