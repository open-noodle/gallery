package de.opennoodle.gallery.proto

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.EdgeEffect
import android.widget.OverScroller
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** From this level on, whole blocks of rows are one bitmap. */
private const val PAGED = 3

private enum class Mode { NONE, PRESS, SCROLL, PINCH, SELECT, SCRUB }

@SuppressLint("ViewConstructor")
class TimelineView(context: Context) : View(context), ScaleGestureDetector.OnScaleGestureListener {
  private val dp = resources.displayMetrics.density
  private var lib: Library? = null
  private var thumbs: Thumbs? = null
  private var pages: Pages? = null

  var onTop: (Int) -> Unit = {}
  var onOpen: (Int, RectF) -> Unit = { _, _ -> }
  var onChrome: (Boolean) -> Unit = {}
  var onLevel: (Int) -> Unit = {}
  var onSelection: (Int) -> Unit = {}
  var hidden = -1
    set(v) {
      field = v
      invalidate()
    }
  var insetTop = 0f
  var insetBottom = 0f
  var ink = Color.BLACK
  var surface = Color.WHITE
    set(v) {
      field = v
      scrimPaint = null
    }
  var accent = Color.BLUE
  var onAccent = Color.WHITE

  // ---- zoom levels ---------------------------------------------------------------------------
  private val cellDp = floatArrayOf(190f, 132f, 100f, 60f, 36f, 22f)
  private val groups = arrayOf(Group.DAY, Group.DAY, Group.DAY, Group.MONTH, Group.MONTH, Group.YEAR)
  private val layouts = arrayOfNulls<GridLayout>(cellDp.size)
  private val last = cellDp.size - 1
  private var zoom = 2f
  private var settled = 2
  private var lastTick = 2

  private fun layout(l: Int): GridLayout = layouts[l] ?: GridLayout(
    lib!!, width, max(2, (width / dp / cellDp[l]).roundToInt()),
    if (l >= 4) dp else 2.5f * dp, groups[l],
    when (groups[l]) { Group.DAY -> 58 * dp; Group.MONTH -> 64 * dp; Group.YEAR -> 92 * dp },
    insetTop + 84 * dp, insetBottom + 120 * dp,
  ).also { layouts[l] = it }

  private fun maxScroll(l: Int = settled) = max(0.0, layout(l).height - height)

  fun setData(l: Library, t: Thumbs, p: Pages) {
    scroller.abortAnimation()
    zoomSpring.cancel()
    zooming = false
    zoom = settled.toFloat()
    lib = l
    thumbs = t
    pages = p
    t.onLoaded = { postInvalidateOnAnimation() }
    relayout()
    titles.clear()
    scroll = 0.0
    selected.clear()
    selectedAt.clear()
    onSelection(0)
    topIndex = -1
    invalidate()
  }

  fun relayout() {
    layouts.fill(null)
    pages?.clear()
    if (lib != null && width > 0) for (l in 0..last) layout(l)
    years = null
    scrimPaint = null
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
    val l = lib ?: return
    val keep = if (ow > 0 && l.size > 0) layouts[settled]?.at(0f, scroll + oh / 3.0, false) ?: -1 else -1
    relayout()
    if (keep >= 0 && w > 0) scroll = (layout(settled).top(keep) - h / 3.0).coerceIn(0.0, maxScroll())
  }

  // ---- scroll --------------------------------------------------------------------------------
  private var scroll = 0.0
  private val scroller = OverScroller(context)
  private val glowTop = EdgeEffect(context)
  private val glowBottom = EdgeEffect(context)
  private var velocity = 0f
  private var topIndex = -1
  private var lastMove = 0L
  private var chrome = true
  private var travel = 0.0

  private fun moveTo(y: Double, user: Boolean) {
    val c = y.coerceIn(0.0, maxScroll())
    val d = c - scroll
    scroll = c
    if (d != 0.0) lastMove = SystemClock.uptimeMillis()
    if (user) {
      travel = if (travel * d < 0) d else travel + d
      if (travel > 64 * dp && scroll > 200 * dp) showChrome(false)
      if (travel < -40 * dp || scroll < 40 * dp) showChrome(true)
    }
    postInvalidateOnAnimation()
  }

  private fun showChrome(v: Boolean) {
    if (v != chrome) {
      chrome = v
      onChrome(v)
    }
  }

  override fun computeScroll() {
    if (lib == null || width == 0) return
    if (scroller.computeScrollOffset()) {
      val before = scroll
      val max = maxScroll()
      moveTo(scroller.currY.toDouble(), true)
      velocity = scroller.currVelocity
      if (scroll <= 0 && before > 0 && glowTop.isFinished) glowTop.onAbsorb(velocity.toInt())
      if (scroll >= max && before < max && glowBottom.isFinished) glowBottom.onAbsorb(velocity.toInt())
      // Adaptive refresh rate: report content speed so the system can pick 120 Hz, or rest.
      if (Build.VERSION.SDK_INT >= 35) frameContentVelocity = velocity
      postInvalidateOnAnimation()
    } else if (mode == Mode.NONE) {
      velocity = 0f
    }
  }

  override fun draw(canvas: Canvas) {
    super.draw(canvas)
    var more = false
    if (!glowTop.isFinished) {
      glowTop.setSize(width, height)
      more = glowTop.draw(canvas)
    }
    if (!glowBottom.isFinished) {
      val s = canvas.save()
      canvas.rotate(180f, width / 2f, height / 2f)
      glowBottom.setSize(width, height)
      more = glowBottom.draw(canvas) || more
      canvas.restoreToCount(s)
    }
    if (more) postInvalidateOnAnimation()
  }

  // ---- pinch ---------------------------------------------------------------------------------
  private val scaler = ScaleGestureDetector(context, this).apply { isQuickScaleEnabled = false }
  private var anchor = 0
  private var anchorY = 0f
  private var cellWant = 0f
  private var pinchSpeed = 0f
  private var zooming = false

  /** Overshoot left by a zoom near either end; eased away instead of snapping. */
  private var slip = 0f
  private val zoomSpring = SpringAnimation(FloatValueHolder()).apply {
    spring = SpringForce().setDampingRatio(0.86f).setStiffness(420f)
    minimumVisibleChange = 0.002f
    addUpdateListener { _, v, _ ->
      zoom = v.coerceIn(0f, last.toFloat())
      tick()
      postInvalidateOnAnimation()
    }
    addEndListener { _, canceled, v, _ -> if (!canceled) finishZoom(v.roundToInt().coerceIn(0, last)) }
  }

  private fun beginZoom(x: Float, y: Float) {
    scroller.abortAnimation()
    if (zooming) {
      zoomSpring.cancel()
    } else {
      val l = layout(settled)
      anchor = l.at(x, scroll + y, false)
      anchorY = (l.top(anchor) - scroll).toFloat() - slip + l.cell / 2
      slip = 0f
      zooming = true
    }
    cellWant = pitchAt(zoom)
  }

  private fun pitchAt(z: Float): Float {
    val a = floor(z).toInt().coerceIn(0, last)
    val b = min(last, a + 1)
    val f = z - a
    return exp(ln(layout(a).pitch) * (1 - f) + ln(layout(b).pitch) * f)
  }

  private fun zoomFor(pitch: Float): Float {
    if (pitch >= layout(0).pitch) return 0f
    for (a in 0 until last) {
      val pa = layout(a).pitch
      val pb = layout(a + 1).pitch
      if (pitch in pb..pa) return a + if (pa == pb) 0f else (ln(pa) - ln(pitch)) / (ln(pa) - ln(pb))
    }
    return last.toFloat()
  }

  private fun tick() {
    val r = zoom.roundToInt()
    if (r != lastTick) {
      lastTick = r
      haptic(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
      onLevel(r)
    }
  }

  private fun haptic(kind: Int) {
    performHapticFeedback(kind)
  }

  override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
    if (mode == Mode.SCRUB || mode == Mode.SELECT) return false
    removeCallbacks(longPress)
    pressed = -1
    mode = Mode.PINCH
    parent.requestDisallowInterceptTouchEvent(true)
    beginZoom(d.focusX, d.focusY)
    return true
  }

  override fun onScale(d: ScaleGestureDetector): Boolean {
    cellWant = (cellWant * d.scaleFactor).coerceIn(layout(last).pitch, layout(0).pitch)
    val z = zoomFor(cellWant)
    pinchSpeed = pinchSpeed * .6f + (z - zoom) / max(1L, d.timeDelta) * 1000f * .4f
    zoom = z
    tick()
    postInvalidateOnAnimation()
    return true
  }

  override fun onScaleEnd(d: ScaleGestureDetector) {
    if (!zooming) return
    settle((zoom + pinchSpeed * .12f).roundToInt().coerceIn(floor(zoom).toInt(), ceil(zoom).toInt()), pinchSpeed)
    pinchSpeed = 0f
  }

  private fun settle(target: Int, v: Float) {
    zoomSpring.cancel()
    if (abs(zoom - target) < .002f) {
      finishZoom(target)
      return
    }
    zoomSpring.setStartValue(zoom).setStartVelocity(v)
    zoomSpring.animateToFinalPosition(target.toFloat())
  }

  private fun finishZoom(l: Int) {
    if (!zooming) return
    zoom = l.toFloat()
    settled = l
    zooming = false
    val g = layout(l)
    val want = g.top(anchor) + g.cell / 2 - anchorY
    scroll = want.coerceIn(0.0, maxScroll(l))
    slip = (want - scroll).toFloat()
    years = null
    lastMove = SystemClock.uptimeMillis()
    tick()
    invalidate()
  }

  fun zoomTo(l: Int) {
    if (lib == null || (l == settled && !zooming)) return
    beginZoom(width / 2f, height * .45f)
    settle(l, 0f)
  }

  /** Where an item sits on screen now, or null when it is outside the viewport. */
  fun rectOf(i: Int): RectF? {
    if (lib == null || i !in 0 until lib!!.size) return null
    val l = layout(settled)
    val x = l.left(i)
    val y = (l.top(i) - scroll).toFloat() - slip
    if (y + l.cell < 0 || y > height) return null
    return RectF(x, y, x + l.cell, y + l.cell)
  }

  /** Puts an item, with its heading when it starts a section, just under the app header. */
  fun jumpTo(i: Int) {
    if (lib == null || width == 0 || i !in 0 until lib!!.size) return
    scroller.abortAnimation()
    zoomSpring.cancel()
    if (zooming) finishZoom(zoom.roundToInt())
    slip = 0f
    val l = layout(settled)
    val s = l.sectionOf(i)
    val y = if (l.starts[s] == i) l.tops[s] else l.top(i)
    scroll = (y - insetTop - 92 * dp).coerceIn(0.0, maxScroll())
    travel = 0.0
    showChrome(true)
    invalidate()
  }

  fun reveal(i: Int) {
    val l = layout(settled)
    val y = l.top(i) - scroll
    if (y < insetTop + 84 * dp || y + l.cell > height - insetBottom - 110 * dp) {
      scroll = (l.top(i) - height * .4).coerceIn(0.0, maxScroll())
      invalidate()
    }
  }

  val corner get() = radius(layout(settled).cell)

  private fun radius(cell: Float) = ((cell / dp - 48f) / 60f).coerceIn(0f, 1f) * 8 * dp

  // ---- selection -----------------------------------------------------------------------------
  private val selected = HashSet<Int>()
  private val selectedAt = HashMap<Int, Long>()
  private var selFrom = -1
  private var selTo = -1
  private var selBase = HashSet<Int>()

  fun clearSelection() {
    val now = SystemClock.uptimeMillis()
    selected.forEach { selectedAt[it] = now }
    selected.clear()
    onSelection(0)
    invalidate()
  }

  private fun select(i: Int, on: Boolean) {
    if (if (on) selected.add(i) else selected.remove(i)) selectedAt[i] = SystemClock.uptimeMillis()
  }

  private fun selectTo(i: Int) {
    if (i < 0 || i == selTo) return
    selTo = i
    val want = HashSet(selBase)
    for (k in min(selFrom, i)..max(selFrom, i)) want.add(k)
    (selected - want).forEach { select(it, false) }
    want.forEach { select(it, true) }
    haptic(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
    onSelection(selected.size)
    postInvalidateOnAnimation()
  }

  private val longPress = Runnable {
    if (mode == Mode.PRESS && pressed >= 0) {
      mode = Mode.SELECT
      parent.requestDisallowInterceptTouchEvent(true)
      selFrom = pressed
      selTo = -1
      selBase = HashSet(selected)
      haptic(HapticFeedbackConstants.LONG_PRESS)
      selectTo(pressed)
      pressed = -1
      post(autoScroll)
    }
  }

  private val autoScroll = object : Runnable {
    override fun run() {
      if (mode != Mode.SELECT) return
      val edge = 110 * dp
      val push = when {
        lastY < edge -> -(edge - lastY) / edge
        lastY > height - edge -> (lastY - (height - edge)) / edge
        else -> 0f
      }
      if (push != 0f) {
        moveTo(scroll + push * 26 * dp, false)
        selectTo(layout(settled).at(lastX, scroll + lastY, false))
      }
      postOnAnimation(this)
    }
  }

  // ---- touch ---------------------------------------------------------------------------------
  private var mode = Mode.NONE
  private var pressed = -1
  private var pressAmount = 0f
  private var pressDraw = -1
  private var downX = 0f
  private var downY = 0f
  private var lastX = 0f
  private var lastY = 0f
  private var tracker: VelocityTracker? = null
  private val config = ViewConfiguration.get(context)
  private val slop = config.scaledTouchSlop

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (lib == null || lib!!.size == 0 || width == 0) return false
    scaler.onTouchEvent(e)
    val tr = tracker ?: VelocityTracker.obtain().also { tracker = it }
    tr.addMovement(e)
    when (e.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        downX = e.x
        downY = e.y
        lastX = e.x
        lastY = e.y
        val moving = !scroller.isFinished
        scroller.abortAnimation()
        if (onHandle(e.x, e.y)) {
          startScrub()
        } else {
          mode = Mode.PRESS
          pressed = if (moving || zooming) -1 else layout(settled).at(e.x, scroll + slip + e.y, true)
          pressDraw = pressed
          if (pressed >= 0) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
        }
        postInvalidateOnAnimation()
      }
      MotionEvent.ACTION_POINTER_UP -> {
        // Re-base so the remaining finger does not jump the list.
        val k = if (e.actionIndex == 0) 1 else 0
        lastX = e.getX(k)
        lastY = e.getY(k)
      }
      MotionEvent.ACTION_MOVE -> {
        when (mode) {
          Mode.PRESS -> if (abs(e.y - downY) > slop || abs(e.x - downX) > slop * 2) {
            removeCallbacks(longPress)
            pressed = -1
            if (!zooming) mode = Mode.SCROLL
            parent.requestDisallowInterceptTouchEvent(true)
          }
          Mode.SCROLL -> drag(e.y - lastY, e.x)
          Mode.SELECT -> selectTo(layout(settled).at(e.x, scroll + e.y, false))
          Mode.SCRUB -> scrub(e.y)
          Mode.PINCH, Mode.NONE -> Unit
        }
        lastX = e.x
        lastY = e.y
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        removeCallbacks(longPress)
        tr.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
        val up = e.actionMasked == MotionEvent.ACTION_UP
        if (mode == Mode.PRESS && up && pressed >= 0) {
          if (selected.isNotEmpty()) {
            select(pressed, pressed !in selected)
            haptic(HapticFeedbackConstants.CONTEXT_CLICK)
            onSelection(selected.size)
          } else {
            rectOf(pressed)?.let { onOpen(pressed, it) }
          }
        }
        if (mode == Mode.SCROLL && up && abs(tr.yVelocity) > config.scaledMinimumFlingVelocity) {
          scroller.fling(0, scroll.toInt(), 0, -tr.yVelocity.toInt(), 0, 0, 0, maxScroll().toInt())
        }
        if (mode == Mode.SCRUB) haptic(HapticFeedbackConstants.GESTURE_END)
        glowTop.onRelease()
        glowBottom.onRelease()
        pressed = -1
        mode = Mode.NONE
        tracker?.recycle()
        tracker = null
        postInvalidateOnAnimation()
      }
    }
    return true
  }

  private fun drag(dy: Float, x: Float) {
    var d = -dy.toDouble()
    val pos = x / width
    if (d > 0 && glowTop.distance > 0f) d += glowTop.onPullDistance((-d / height).toFloat(), pos) * height
    if (d < 0 && glowBottom.distance > 0f) d -= glowBottom.onPullDistance((d / height).toFloat(), 1 - pos) * height
    val before = scroll
    moveTo(scroll + d, true)
    val over = d - (scroll - before)
    if (over < -0.5) glowTop.onPullDistance((-over / height).toFloat(), pos)
    if (over > 0.5) glowBottom.onPullDistance((over / height).toFloat(), 1 - pos)
  }

  // ---- scrubber: the library as a ribbon of its own colours ------------------------------------
  private var shown = 0f
  private var grab = 0f
  private var scrubMonth = 0
  private val ribbonCount = 150
  private var ribbon = IntArray(0)
  private var years: List<Pair<String, Float>>? = null
  private val trackTop get() = insetTop + 96 * dp
  private val trackBottom get() = height - insetBottom - 104 * dp

  val track get() = trackTop to trackBottom
  val count get() = lib?.size ?: 0
  val level get() = settled
  val columns get() = (0..last).map { layout(it).cols }

  fun handleY(): Float {
    val m = maxScroll()
    return trackTop + (trackBottom - trackTop) * (if (m > 0) scroll / m else 0.0).toFloat()
  }

  private fun onHandle(x: Float, y: Float) =
    shown > .3f && x > width - 44 * dp && abs(y - handleY()) < 40 * dp && !zooming && selected.isEmpty()

  private fun startScrub() {
    mode = Mode.SCRUB
    parent.requestDisallowInterceptTouchEvent(true)
    haptic(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.LONG_PRESS)
    buildRibbon()
    scrubMonth = lib!!.month[max(0, topIndex)]
    showChrome(false)
  }

  private fun scrub(y: Float) {
    val f = ((y - trackTop) / (trackBottom - trackTop)).coerceIn(0f, 1f)
    moveTo(f.toDouble() * maxScroll(), false)
    val m = lib!!.month[layout(settled).at(0f, scroll + insetTop + 100 * dp, false)]
    if (m != scrubMonth) {
      val year = m / 12 != scrubMonth / 12
      scrubMonth = m
      haptic(
        when {
          Build.VERSION.SDK_INT < 34 -> HapticFeedbackConstants.CLOCK_TICK
          year -> HapticFeedbackConstants.SEGMENT_TICK
          else -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        },
      )
    }
  }

  private fun buildRibbon() {
    if (years != null) return
    val l = lib!!
    val g = layout(settled)
    val hsv = FloatArray(3)
    ribbon = IntArray(ribbonCount) { k ->
      val y0 = g.height * k / ribbonCount
      val a = g.at(0f, y0, false)
      val b = g.at(width.toFloat(), y0 + g.height / ribbonCount, false)
      var best = l.color[a]
      var score = -1f
      val step = max(1, (b - a) / 24)
      var i = a
      while (i <= b) {
        Color.colorToHSV(l.color[i], hsv)
        val s = hsv[1] * .8f + hsv[2] * .2f
        if (s > score) {
          score = s
          best = l.color[i]
        }
        i += step
      }
      Color.colorToHSV(best, hsv)
      hsv[1] = (hsv[1] * 1.35f).coerceAtMost(.9f)
      hsv[2] = hsv[2].coerceIn(.45f, .92f)
      Color.HSVToColor(hsv)
    }
    val out = ArrayList<Pair<String, Float>>()
    var prev = Int.MIN_VALUE
    var prevY = -1e9f
    for (s in 0 until g.sections) {
      val yr = l.month[g.starts[s]] / 12
      if (yr == prev) continue
      prev = yr
      val y = trackTop + (trackBottom - trackTop) * (g.tops[s] / max(1.0, maxScroll())).toFloat().coerceIn(0f, 1f)
      if (y - prevY > 26 * dp) {
        out.add(yr.toString() to y)
        prevY = y
      }
    }
    years = out
  }

  private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rect = RectF()

  private fun bulge(y: Float, at: Float): Float {
    val d = (y - at) / (64 * dp)
    return exp(-d * d)
  }

  private fun drawScrubber(c: Canvas, now: Long) {
    if (maxScroll() < height * 2) return
    val wantShown = if (mode == Mode.SCRUB || now - lastMove < 1200) 1f else 0f
    val wantGrab = if (mode == Mode.SCRUB) 1f else 0f
    shown = ease(shown, wantShown, .16f)
    grab = ease(grab, wantGrab, .2f)
    if (shown != wantShown || grab != wantGrab) animating = true
    else if (wantShown == 1f && mode != Mode.SCRUB) postInvalidateDelayed(1250 - (now - lastMove).coerceIn(0, 1200))
    val hy = handleY()
    val right = width - 6 * dp
    if (grab > .01f) {
      buildRibbon()
      drawScrim(c)
      val a = (255 * grab).toInt()
      val h = (trackBottom - trackTop) / ribbonCount
      for (k in 0 until ribbonCount) {
        val y = trackTop + k * h
        val w = 3 * dp + (9 * dp + 46 * dp * bulge(y, hy)) * grab
        ribbonPaint.color = ribbon[k]
        ribbonPaint.alpha = a
        rect.set(right - w, y + .5f * dp, right, y + h - .5f * dp)
        c.drawRoundRect(rect, h / 2, h / 2, ribbonPaint)
      }
      label.textSize = 13 * dp
      label.typeface = medium
      for ((t, y) in years.orEmpty()) {
        val b = bulge(y, hy)
        label.color = ink
        label.alpha = (235 * grab * (1 - b * 1.4f).coerceIn(0f, 1f)).toInt()
        c.drawText(t, right - (24 * dp + 46 * dp * b) * grab - label.measureText(t), y + 5 * dp, label)
      }
      val text = monthName(scrubMonth)
      label.textSize = 22 * dp
      label.typeface = bold
      val bx = right - 72 * dp * grab
      rect.set(bx - label.measureText(text) - 44 * dp, hy - 27 * dp, bx, hy + 27 * dp)
      ribbonPaint.color = accent
      ribbonPaint.alpha = a
      c.drawRoundRect(rect, 27 * dp, 27 * dp, ribbonPaint)
      label.color = onAccent
      label.alpha = a
      c.drawText(text, rect.left + 22 * dp, hy + 8 * dp, label)
    }
    val idle = shown * (1 - grab)
    if (idle > .01f) {
      ribbonPaint.color = accent
      ribbonPaint.alpha = (255 * idle).toInt()
      rect.set(right - 6 * dp, hy - 24 * dp, right, hy + 24 * dp)
      c.drawRoundRect(rect, 3 * dp, 3 * dp, ribbonPaint)
    }
  }

  private var scrimPaint: Paint? = null

  private fun drawScrim(c: Canvas) {
    val p = scrimPaint ?: Paint().apply {
      shader = LinearGradient(width - 220 * dp, 0f, width.toFloat(), 0f, surface and 0xFFFFFF, (surface and 0xFFFFFF) or (0xE6 shl 24), Shader.TileMode.CLAMP)
    }.also { scrimPaint = it }
    p.alpha = (255 * grab).toInt()
    c.drawRect(width - 220 * dp, 0f, width.toFloat(), height.toFloat(), p)
  }

  private var frameDt = 1f
  private var lastFrame = 0L

  private fun ease(v: Float, to: Float, k: Float): Float {
    val r = v + (to - v) * (1 - (1 - k).pow(frameDt))
    return if (abs(r - to) < .004f) to else r
  }

  // ---- drawing -------------------------------------------------------------------------------
  private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
  private val label = Paint(Paint.ANTI_ALIAS_FLAG)
  private val path = Path()
  private val bold = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 700, false)
  private val medium = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 500, false)
  private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private var animating = false
  private var drawnAt = 0.0
  private var pace = 0f
  private var fast = false
  private val wantPages = ArrayList<Page>()
  private var onScreen = 0
  private var lines = FloatArray(0)
  private val gapPaint = Paint()
  private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val tinyPaint = Paint().apply { isFilterBitmap = false }
  private val srcRect = Rect()
  val filled get() = pages?.ready == true
  private var firstSeen = 0
  private var lastSeen = 0

  // CPU time only, so a busy host does not count. Logged every 100 frames: adb logcat -s proto
  private val cost = LongArray(100)
  private var costN = 0

  override fun onDraw(c: Canvas) {
    val t0 = Debug.threadCpuTimeNanos()
    paintFrame(c)
    cost[costN++] = Debug.threadCpuTimeNanos() - t0
    if (costN == cost.size) {
      cost.sort()
      Log.i("proto", "onDraw cpu ms z=%d p50=%.2f p90=%.2f p99=%.2f".format(settled, cost[50] / 1e6, cost[90] / 1e6, cost[98] / 1e6))
      costN = 0
    }
  }

  private fun paintFrame(c: Canvas) {
    val l = lib ?: return
    if (l.size == 0 || width == 0) return
    val now = SystemClock.uptimeMillis()
    thumbs?.drain(24)
    frameDt = ((now - lastFrame) / 16.67f).coerceIn(.2f, 3f)
    // Screens per second. Above a few, nobody can read the photos, so nothing is worth loading yet.
    val speed = if (zooming) 0f else (abs(scroll - drawnAt) / height / ((now - lastFrame).coerceIn(4, 100) / 1000f)).toFloat()
    drawnAt = scroll
    pace = max(speed, pace * .6f)
    fast = pace > 5f
    wantPages.clear()
    lastFrame = now
    animating = false
    firstSeen = Int.MAX_VALUE
    lastSeen = 0
    val wantPress = if (pressed >= 0) 1f else 0f
    pressAmount = ease(pressAmount, wantPress, .3f)
    if (pressAmount != wantPress) animating = true

    if (!zooming) {
      if (slip != 0f) {
        slip = if (abs(slip) < .5f) 0f else ease(slip, 0f, .18f)
        animating = true
      }
      drawGrid(c, layout(settled), 1f, 0f, -scroll - slip, 1f, now)
      if (firstSeen <= lastSeen) thumbs?.window(firstSeen, lastSeen)
      onScreen = wantPages.size
      if (!fast) prefetch()
      val i = layout(settled).at(0f, scroll + insetTop + 100 * dp, false)
      if (i != topIndex) {
        topIndex = i
        post { onTop(i) }
      }
      drawScrubber(c, now)
    } else {
      // Two layouts, both scaled so the pinched photo has the same size and place in each, cross-faded.
      val a = floor(zoom).toInt().coerceIn(0, last)
      val b = min(last, a + 1)
      val f = zoom - a
      val la = layout(a)
      val lb = layout(b)
      val pitch = pitchAt(zoom)
      val ax = la.left(anchor) + la.cell / 2
      val bx = lb.left(anchor) + lb.cell / 2
      val px = ax + (bx - ax) * f
      val sa = pitch / la.pitch
      val sb = pitch / lb.pitch
      val fade = 1 - f * f * (3 - 2 * f)
      if (f > .001f) drawGrid(c, lb, sb, px - bx * sb, anchorY - (lb.top(anchor) + lb.cell / 2) * sb, 1f, now)
      drawGrid(c, la, sa, px - ax * sa, anchorY - (la.top(anchor) + la.cell / 2) * sa, fade, now)
      onScreen = wantPages.size
      if (firstSeen <= lastSeen) thumbs?.window(firstSeen, lastSeen)
    }
    pages?.want(wantPages, onScreen, fast, 8L * width * height * 4)
    thumbs?.flush()
    if (fast) animating = true
    if (animating) postInvalidateOnAnimation()
  }

  private fun tier(cell: Float) = when {
    cell <= 120 -> 0
    cell <= 480 -> 1
    else -> 2
  }

  private fun prefetch() {
    val g = layout(settled)
    if (settled >= PAGED) {
      // One page either side.
      for ((y, sec) in listOf(scroll + height + 256 * dp to 1, scroll - 256 * dp to -1)) {
        if (y < 0 || y > g.height || sec == 0) continue
        val s = g.sectionAt(y)
        val block = (max(0.0, y - g.tops[s] - g.header) / g.pitch).toInt() / pages!!.rowsPerPage(g)
        if (block * pages!!.rowsPerPage(g) >= g.rows(s)) continue
        val p = pages!!.get(g, settled, s, block)
        if (p !in wantPages) wantPages.add(p)
      }
      return
    }
    if (mode == Mode.SCRUB || firstSeen > lastSeen) return
    val n = (lastSeen - firstSeen + 1).coerceIn(0, 300)
    val t = tier(g.cell)
    for (i in lastSeen + 1..min(lib!!.size - 1, lastSeen + n)) thumbs!!.request(i, t)
    for (i in max(0, firstSeen - n / 2) until firstSeen) thumbs!!.request(i, t)
  }

  private fun drawGrid(c: Canvas, g: GridLayout, s: Float, ox: Float, oy: Double, alpha: Float, now: Long) {
    if (alpha < .004f) return
    val l = lib!!
    val lo = -oy / s
    val hi = (height - oy) / s
    val step = g.pitch * s
    val size = g.cell * s
    val colA = floor(-ox / step).toInt()
    val colB = floor((width - ox - .5f) / step).toInt()
    val r = radius(size)
    val t = tier(g.cell)
    val level = layouts.indexOf(g)
    var sec = g.sectionAt(lo)
    while (sec < g.sections && g.tops[sec] < hi) {
      val top = g.tops[sec] + g.header
      val start = g.starts[sec]
      val end = g.end(sec)
      if (top > lo) drawHeader(c, g, sec, (oy + g.tops[sec] * s).toFloat(), ox, s, alpha)
      val r0 = max(0, ((lo - top) / g.pitch).toInt())
      val r1 = min(g.rows(sec) - 1, ((hi - top) / g.pitch).toInt())
      if (level >= PAGED) {
        if (hi > top && r1 >= r0) drawPages(c, g, level, sec, r0, r1, s, ox, oy + top * s, alpha, now)
        sec++
        continue
      }
      for (row in r0..r1) {
        val y = (oy + (top + row * g.pitch.toDouble()) * s).toFloat()
        for (col in colA..colB) {
          // Past the edges the row simply continues, so a pinch never uncovers blank margins.
          val i = start + row * g.cols + col
          if (i < start || i >= end) continue
          drawCell(c, l, i, ox + col * step, y, size, r, t, alpha, now)
          if (i < firstSeen) firstSeen = i
          if (i > lastSeen) lastSeen = i
        }
      }
      sec++
    }
  }

  // ---- dense levels ----------------------------------------------------------------------------
  private fun drawPages(c: Canvas, g: GridLayout, level: Int, sec: Int, r0: Int, r1: Int, s: Float, ox: Float, y0: Double, alpha: Float, now: Long) {
    val store = pages!!
    val n = store.rowsPerPage(g)
    for (block in r0 / n..r1 / n) {
      val p = store.get(g, level, sec, block)
      wantPages.add(p)
      store.refresh(p, now)
      // Whole pixels when at rest, so the bitmap is copied, not resampled.
      val y = (y0 + block * n * g.pitch.toDouble() * s).let { if (s == 1f) Math.round(it).toFloat() else it.toFloat() }
      val t = if (p.shown == null) 0f else ((now - p.born) / Pages.FADE.toFloat()).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
      if (t < 1f) {
        val b = p.before
        if (b != null) {
          drawPage(c, b, ox, y, s, alpha)
        } else {
          tinyPaint.alpha = (255 * alpha).toInt()
          rect.set(ox, y, ox + g.cols * g.pitch * s, y + p.rows * g.pitch * s)
          c.drawBitmap(p.tiny, null, rect, tinyPaint)
          drawGaps(c, p, ox, y, s, alpha)
        }
        if (p.shown != null) animating = true
      }
      p.shown?.let { drawPage(c, it, ox, y, s, alpha * t) }
      if (p.before != null || p.fresh != null) animating = true
      if (p.first < firstSeen) firstSeen = p.first
      if (p.until - 1 > lastSeen) lastSeen = p.until - 1
      if (selected.isNotEmpty() || selectedAt.isNotEmpty() || hidden in p.first until p.until) {
        for (i in p.first until p.until) if (i == hidden || i in selected || i in selectedAt) {
          val k = i - p.first
          drawMarked(c, p, i, ox + (k % g.cols) * g.pitch * s, y + (k / g.cols) * g.pitch * s, g.cell * s, (k % g.cols) * g.pitch, (k / g.cols) * g.pitch, alpha, now)
        }
      }
    }
  }

  /** Cuts the same gaps into the colour placeholder that the photos have, so nothing shifts when they arrive. */
  private fun drawGaps(c: Canvas, p: Page, ox: Float, y: Float, s: Float, alpha: Float) {
    val g = p.g
    val n = (g.cols - 1 + p.rows) * 4
    if (lines.size < n) lines = FloatArray(n)
    val w = g.cols * g.pitch * s
    val h = p.rows * g.pitch * s
    val mid = (g.cell + g.pitch) / 2
    var k = 0
    for (col in 0 until g.cols - 1) {
      val x = ox + (col * g.pitch + mid) * s
      lines[k++] = x; lines[k++] = y; lines[k++] = x; lines[k++] = y + h
    }
    for (row in 0 until p.rows) {
      val yy = y + (row * g.pitch + mid) * s
      lines[k++] = ox; lines[k++] = yy; lines[k++] = ox + w; lines[k++] = yy
    }
    gapPaint.color = surface
    gapPaint.alpha = (255 * alpha).toInt()
    gapPaint.strokeWidth = (g.pitch - g.cell) * s
    c.drawLines(lines, 0, n, gapPaint)
  }

  private fun drawPage(c: Canvas, b: Bitmap, x: Float, y: Float, s: Float, alpha: Float) {
    pagePaint.alpha = (255 * alpha).toInt()
    if (s == 1f) {
      c.drawBitmap(b, x, y, pagePaint)
    } else {
      rect.set(x, y, x + b.width * s, y + b.height * s)
      c.drawBitmap(b, null, rect, pagePaint)
    }
  }

  /** A selected cell, or the one open in the viewer, drawn over its page. */
  private fun drawMarked(c: Canvas, p: Page, i: Int, x: Float, y: Float, size: Float, px: Float, py: Float, alpha: Float, now: Long) {
    fill.color = surface
    fill.alpha = (255 * alpha).toInt()
    c.drawRect(x, y, x + size, y + size, fill)
    if (i == hidden) return
    var sel = if (i in selected) 1f else 0f
    selectedAt[i]?.let {
      val t = ((now - it) / 220f).coerceIn(0f, 1f)
      sel = if (sel == 1f) t else 1 - t
      if (t < 1f) animating = true else selectedAt.remove(i)
    }
    fill.color = accent
    fill.alpha = (110 * alpha * sel).toInt()
    c.drawRect(x, y, x + size, y + size, fill)
    val d = size * .1f * sel
    rect.set(x + d, y + d, x + size - d, y + size - d)
    val b = p.shown
    if (b != null) {
      srcRect.set(px.roundToInt(), py.roundToInt(), (px + p.g.cell).roundToInt(), (py + p.g.cell).roundToInt())
      pagePaint.alpha = (255 * alpha).toInt()
      c.drawBitmap(b, srcRect, rect, pagePaint)
    } else {
      fill.color = lib!!.color[i]
      c.drawRect(rect, fill)
    }
    if (sel > 0f && size > 14 * dp) {
      fill.color = accent
      c.drawCircle(x + size * .22f, y + size * .22f, size * .16f * sel, fill)
    }
  }

  private fun drawCell(
    c: Canvas, l: Library, i: Int, x0: Float, y0: Float, size0: Float, r0: Float, tier: Int, alpha: Float, now: Long,
  ) {
    if (i == hidden) return
    var x = x0
    var y = y0
    var size = size0
    var r = r0
    var sel = if (selected.isNotEmpty() && i in selected) 1f else 0f
    val at = if (selectedAt.isEmpty()) null else selectedAt[i]
    if (at != null) {
      val p = ((now - at) / 220f).coerceIn(0f, 1f)
      val q = p - 1
      sel = if (sel == 1f) 1 + 2.7f * q * q * q + 1.7f * q * q else 1 - p // overshoots slightly on the way in
      if (p < 1f) animating = true else selectedAt.remove(i)
    }
    val solid = sel.coerceIn(0f, 1f)
    if (solid > 0f) {
      fill.color = accent
      fill.alpha = (60 * alpha * solid).toInt()
      c.drawRect(x, y, x + size, y + size, fill)
    }
    var shrink = sel * .16f
    if (i == pressDraw) shrink += pressAmount * .05f
    if (shrink != 0f) {
      val d = size * shrink / 2
      x += d
      y += d
      size -= d * 2
      r += solid * min(14 * dp, size * .16f)
    }
    val th = thumbs!!
    var top = th.get(i, tier)
    if (top == null) {
      if (!fast) th.request(i, tier)
      top = when (tier) {
        2 -> th.get(i, 1) ?: th.get(i, 0)
        1 -> th.get(i, 2) ?: th.get(i, 0)
        else -> th.get(i, 1) ?: th.get(i, 2)
      }
    }
    val fade = if (top == null) 0f else ((now - top.born) / 160f).coerceIn(0f, 1f)
    if (fade < 1f) {
      val h = th.get(i, HASH)
      if (h != null) {
        drawThumb(c, h, x, y, size, r, alpha)
      } else {
        if (!fast) th.request(i, HASH)
        fill.color = l.color[i]
        fill.alpha = (255 * alpha).toInt()
        c.drawRoundRect(x, y, x + size, y + size, r, r, fill)
      }
      if (top != null) animating = true
    }
    if (top != null) drawThumb(c, top, x, y, size, r, alpha * fade)
    if (l.video[i] && size > 70 * dp) {
      fill.color = Color.WHITE
      fill.alpha = (230 * alpha).toInt()
      val px = x + size - 20 * dp
      val py = y + 9 * dp
      path.rewind()
      path.moveTo(px, py)
      path.lineTo(px + 10 * dp, py + 6 * dp)
      path.lineTo(px, py + 12 * dp)
      path.close()
      c.drawPath(path, fill)
    }
    if (solid > 0f && size > 30 * dp) {
      val cx = x + 4 * dp
      val cy = y + 4 * dp
      fill.color = accent
      fill.alpha = (255 * alpha * solid).toInt()
      c.drawCircle(cx + 7 * dp, cy + 7 * dp, 11 * dp * sel, fill)
      check.color = onAccent
      check.alpha = (255 * alpha * solid).toInt()
      check.strokeWidth = 2.2f * dp
      path.rewind()
      path.moveTo(cx + 2.4f * dp, cy + 7.2f * dp)
      path.lineTo(cx + 5.8f * dp, cy + 10.6f * dp)
      path.lineTo(cx + 12 * dp, cy + 3.8f * dp)
      c.drawPath(path, check)
    }
  }

  private fun drawThumb(c: Canvas, t: Thumb, x: Float, y: Float, size: Float, r: Float, alpha: Float) {
    val k = size / t.side
    t.paint.alpha = (255 * alpha).toInt()
    val save = c.save()
    c.translate(x, y)
    c.scale(k, k)
    if (r > .5f) c.drawRoundRect(0f, 0f, t.side, t.side, r / k, r / k, t.paint) else c.drawRect(0f, 0f, t.side, t.side, t.paint)
    c.restoreToCount(save)
  }

  private val titles = HashMap<Int, Pair<String, String>>()
  private val dayFmt = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())
  private val dayYearFmt = DateTimeFormatter.ofPattern("EEE d MMMM yyyy", Locale.getDefault())
  private val thisYear = LocalDate.now().year

  private fun title(g: GridLayout, s: Int): Pair<String, String> = titles.getOrPut(g.starts[s] * 3 + g.group.ordinal) {
    val l = lib!!
    val i = g.starts[s]
    val n = g.end(s) - i
    when (g.group) {
      Group.DAY -> {
        val d = l.date(i)
        val places = LinkedHashSet<String>()
        for (k in i until min(i + 60, g.end(s))) l.place[k]?.let { if (places.size < 2) places.add(it) }
        d.format(if (d.year == thisYear) dayFmt else dayYearFmt) to places.joinToString(" · ")
      }
      Group.MONTH -> monthName(l.month[i]) to "$n"
      Group.YEAR -> (l.month[i] / 12).toString() to "%,d".format(n)
    }
  }

  private fun drawHeader(c: Canvas, g: GridLayout, s: Int, y: Float, ox: Float, k: Float, alpha: Float) {
    val (t, sub) = title(g, s)
    val base = y + g.header * k - 14 * dp * k
    label.typeface = bold
    label.textSize = when (g.group) { Group.DAY -> 18f; Group.MONTH -> 26f; Group.YEAR -> 52f } * dp * k
    label.color = ink
    label.alpha = (255 * alpha).toInt()
    c.drawText(t, ox + 16 * dp * k, base, label)
    if (sub.isNotEmpty()) {
      val sx = ox + 26 * dp * k + label.measureText(t)
      label.typeface = medium
      label.textSize = 13 * dp * k
      label.alpha = (150 * alpha).toInt()
      if (sx + label.measureText(sub) < ox + (width - 8 * dp) * k) c.drawText(sub, sx, base, label)
    }
  }

  private fun monthName(m: Int): String =
    LocalDate.of(m / 12, m % 12 + 1, 1).month.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " " + m / 12
}
