package de.opennoodle.gallery.ui.timeline.overview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import androidx.core.graphics.withClip
import androidx.core.graphics.withRotation
import androidx.core.graphics.withSave
import androidx.core.view.ViewCompat
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.timeline.SheetDrag
import de.opennoodle.gallery.ui.timeline.scrub.ScrubColors
import de.opennoodle.gallery.ui.timeline.scrub.ScrubMark
import de.opennoodle.gallery.ui.timeline.scrub.ScrubTrackArea
import de.opennoodle.gallery.ui.timeline.scrub.ScrubYear
import de.opennoodle.gallery.ui.timeline.scrub.Scrubbed
import de.opennoodle.gallery.ui.timeline.scrub.Scrubber
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the cards tell whoever shows them. Main thread. */
interface CardsListener {
  /** A card, or a bar on it, was tapped at ([x], [y]) of the view: what it stands for begins at [position]. */
  fun onOpen(position: Int, x: Float, y: Float) = Unit

  /** The user moved to the card of [span]. Nothing else ever calls this: not a rotation, a change of the list or of the columns. */
  fun onMoved(span: Span) = Unit

  /** It moved by [by] pixels and is [offset] from the top. Only what the user did. */
  fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = Unit

  /** The user changed how many stand in a row. */
  fun onColumns(columns: Int) = Unit

  /** Where it is now, to come back to, whoever moved it. */
  fun onPlace(place: CardAnchor?) = Unit

  /** How far it is from the top, in pixels, after a frame that moved it, whoever moved it. */
  fun onOffset(offset: Float) = Unit
}

/** Draws inside [draw], so that a benchmark can count what drawing makes. */
fun interface CardsFrameHook {
  fun draw(body: () -> Unit)
}

/**
 * Years ([yearly]) or Months: cards at known places, two fingers for how many in a row, the scrubber. What is where is [CardScroll]'s,
 * what it looks like [CardPainter]'s; here are fingers, keys and frames, and [CardNodes] for screen readers.
 *
 * A card is a layer of its own, made when it comes in. Scrolling moves layers: nothing is composed, measured or drawn anew.
 */
@SuppressLint("ViewConstructor")
class CardsView(context: Context, val yearly: Boolean, fontScale: Float = context.resources.configuration.fontScale) : View(context) {
  private enum class Mode { None, Press, Scroll, Pinch, Scrub }

  private val dp = resources.displayMetrics.density
  private val config = ViewConfiguration.get(context)
  private val slop = config.scaledTouchSlop

  internal val sizes = CardSizes(dp, fontScale)
  internal val scroll = CardScroll { index, columns ->
    if (yearly) CardPlaces.years(index, sizes, inner, columns, head) else CardPlaces.months(index, sizes, inner, columns, head)
  }
  internal val painter = CardPainter(scroll, sizes, yearly)
  private val area = ScrubTrackArea()
  private val list = CardsScrubbed()
  val scrubber = Scrubber(area, list, dp, fontScale) { play(it) }
  internal val scrubbed: Scrubbed get() = list
  internal val nodes = CardNodes(this)

  var listener: CardsListener = object : CardsListener {}
  var frameHook: CardsFrameHook? = null
  var play: (Haptic) -> Unit = {}

  /** Uptime in milliseconds. A test's own. */
  var clock: () -> Long = SystemClock::uptimeMillis

  init {
    isFocusable = true
    defaultFocusHighlightEnabled = false
    ViewCompat.setAccessibilityDelegate(this, nodes)
  }

  // ---- what it shows

  var covers: OverviewTiles? = null
    set(value) {
      if (field === value) return
      field?.let { if (it.onReady === wake) it.onReady = {} }
      field = value
      painter.covers = value?.tiles
      painter.forget()
      if (isAttachedToWindow) value?.onReady = wake
      invalidate()
    }

  var words: OverviewWords? = null
    set(value) {
      if (field === value) return
      field = value
      painter.words = value
      scrubber.reset()
      nodes.changed()
      invalidate()
    }

  var policy: MotionPolicy
    get() = painter.policy
    set(value) {
      painter.policy = value
    }

  var colors: CardColors
    get() = painter.colors
    set(value) {
      if (painter.colors == value) return
      painter.colors = value
      invalidate()
    }
  var scrubColors: ScrubColors by scrubber::colors

  var flags: OverviewFlags = OverviewFlags()
    set(value) {
      if (field == value) return
      field = value
      painter.daysPanel = value.daysPanel
      painter.forget()
      remeasure()
    }

  /** Covered, or the page comes in: nothing is asked for and what a finger began ends. */
  var hold = false
    set(value) {
      if (field == value) return
      field = value
      painter.hold = value
      if (value) {
        stop()
        covers?.let { it.tiles.trim(it.tiles.budget / 4) }
        postDelayed(lettingGo, KEPT_MS)
      } else removeCallbacks(lettingGo)
      invalidate()
    }

  // Who looks at something else for a while has its pictures' memory.
  private val lettingGo = Runnable {
    painter.forget()
    covers?.tiles?.clear()
  }

  private var topInset = 0f
  private var bottomInset = 0f
  private var head = 0f
  private var foot = 0f
  private val inner get() = max(1f, width - 2 * sizes.side)

  /** What lies over it, in pixels: bars of the system; [head] and [foot] include them and the page's own header and dock. */
  fun setRoom(topInset: Float, bottomInset: Float, head: Float, foot: Float) {
    if (this.topInset == topInset && this.bottomInset == bottomInset && this.head == head && this.foot == foot) return
    this.topInset = topInset
    this.bottomInset = bottomInset
    this.head = head
    this.foot = foot
    remeasure()
  }

  /** How many in a row the user chose, 0 for none. */
  var chosenColumns = 0
    set(value) {
      if (field == value) return
      field = value
      if (!isLaidOut || index == null) return
      val to = columnsFor()
      if (to == scroll.columns) return
      if (!scroll.changeTo(to, width.toFloat())) return
      columnsChanged()
    }

  val columns: Int get() = scroll.columns
  val mostColumns: Int get() = scroll.mostColumns

  private fun columnsFor(): Int {
    val own = if (yearly) sizes.yearColumns(inner, flags.yearColumns) else 1
    return (if (chosenColumns == 0) own else chosenColumns).coerceIn(1, sizes.mostColumns(inner))
  }

  private var index: OverviewIndex? = null
  private var start: CardAnchor? = null
  private var startPosition = -1
  private var wasPlaced = false

  /**
   * The list as it is now, null while it is not known. The first one opens at [anchor], or where [position] is; a later one leaves
   * the card that is read where it is.
   */
  fun submit(index: OverviewIndex?, anchor: CardAnchor? = null, position: Int = -1) {
    if (index === this.index && index != null) return
    this.index = index
    if (!wasPlaced) {
      start = anchor
      startPosition = position
    }
    scrubber.reset()
    remeasure()
  }

  val isLoading: Boolean get() = index == null

  private fun remeasure() {
    // Below the header and above the bar, as far as the page says they reach.
    area.set(width, height, head, height - foot, isRtl, Scrubber.INSET * dp)
    painter.rtl = isRtl
    painter.width = width
    if (width == 0 || height == 0) return
    if (mode == Mode.Scroll || mode == Mode.Pinch) stop()
    scroll.show(index, columnsFor(), sizes.mostColumns(inner), height.toFloat(), head, foot, start, startPosition)
    if (scroll.hasCards) {
      wasPlaced = true
      start = null
      startPosition = -1
    }
    for (one in ends) one.size(width, height)
    nodes.changed()
    tellPlace()
    tellOffset()
    invalidate()
  }

  private val isRtl get() = layoutDirection == LAYOUT_DIRECTION_RTL

  override fun onSizeChanged(w: Int, h: Int, oldWidth: Int, oldHeight: Int) {
    scrubber.reset()
    remeasure()
  }

  override fun onRtlPropertiesChanged(layoutDirection: Int) {
    super.onRtlPropertiesChanged(layoutDirection)
    remeasure()
  }

  private val wake: () -> Unit = { postInvalidateOnAnimation() }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    covers?.onReady = wake
  }

  override fun onDetachedFromWindow() {
    covers?.let { if (it.onReady === wake) it.onReady = {} }
    stop()
    removeCallbacks(resting)
    removeCallbacks(lettingGo)
    super.onDetachedFromWindow()
  }

  /** Out of sight, or out of its window, its layers would keep pictures that were let go. */
  override fun onWindowVisibilityChanged(visibility: Int) {
    super.onWindowVisibilityChanged(visibility)
    if (visibility != VISIBLE) painter.forget()
  }

  // ---- going places

  /** The photo is in the card that is read. */
  fun isAt(position: Int): Boolean = scroll.first()?.span?.let { position in it } == true

  /** Puts a photo's card under the header, without motion. Not the user's doing. */
  fun showPhoto(position: Int) {
    if (!wasPlaced) {
      start = null
      startPosition = position
      return
    }
    scroller.abortAnimation()
    scroll.moveTo(scroll.placeOf(position))
    tellPlace()
    nodes.changed()
    invalidate()
  }

  fun scrollToTop() {
    if (!scroll.hasCards) return
    scroller.abortAnimation()
    if (scroll.y > height * 3) scroll.moveTo(height * 3f)
    if (policy.reduced) return moveTo(0f)
    scroller.startScroll(0, scroll.y.roundToInt(), 0, -scroll.y.roundToInt(), Duration.Slow.millis)
    postInvalidateOnAnimation()
  }

  /** One column more or fewer, for who cannot or will not use two fingers. */
  fun stepColumns(by: Int): Boolean {
    val to = (scroll.columns + by).coerceIn(1, scroll.mostColumns)
    if (!scroll.changeTo(to, width.toFloat())) return false
    chosenQuietly(to)
    columnsChanged()
    return true
  }

  private fun chosenQuietly(columns: Int) {
    if (chosenColumns != columns) {
      // Set without another step: the list is there already.
      chosenColumns = columns
      listener.onColumns(columns)
    }
  }

  private fun columnsChanged() {
    play(Haptic.Tick)
    scrubber.reset()
    nodes.changed()
    tellPlace()
    postInvalidateOnAnimation()
  }

  /** Where it is, to come back to. */
  val place: CardAnchor? get() = scroll.anchor()

  private var placeTold: CardAnchor? = null

  private fun tellPlace() {
    val place = scroll.anchor()
    if (place == placeTold) return
    placeTold = place
    listener.onPlace(place)
  }

  // ---- scrolling

  private val scroller = OverScroller(context)
  private val ends = arrayOf(EndStretch(context), EndStretch(context))
  private var spanTold: Span? = null

  /** The user's doing: this alone moves what Years, Months and All share. */
  private fun moveTo(to: Float) {
    val by = scroll.moveTo(to)
    if (by != 0f) {
      scrubber.moved(clock())
      val span = scroll.first()?.span
      if (span != null && span !== spanTold) {
        spanTold = span
        listener.onMoved(span)
      }
    }
    listener.onScrolled(by, scroll.y, scroll.y >= scroll.most - 4 * dp)
    tellOffset()
    postInvalidateOnAnimation()
  }

  // Wherever it moved, and after each frame: a pinch and the settling after it move it too.
  private fun tellOffset() {
    if (scroll.y == toldOffset) return
    toldOffset = scroll.y
    listener.onOffset(scroll.y)
  }

  override fun computeScroll() {
    if (!scroll.hasCards || !scroller.computeScrollOffset()) return
    val before = scroll.y
    val most = scroll.most
    moveTo(scroller.currY.toFloat())
    if (scroll.y <= 0f && before > 0f && scroller.finalY <= 0) absorb(0)
    if (scroll.y >= most && before < most) absorb(1)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) frameContentVelocity = scroller.currVelocity
    postInvalidateOnAnimation()
  }

  private fun absorb(end: Int) {
    if (ends[end].isFinished && isFlinging) ends[end].effect.onAbsorb(scroller.currVelocity.toInt())
    scroller.abortAnimation()
  }

  private var isFlinging = false

  private fun fling(velocity: Float) {
    isFlinging = true
    val most = scroll.most.roundToInt()
    // A little past the ends, so that it arrives there with the speed it has.
    scroller.fling(0, scroll.y.roundToInt(), 0, velocity.roundToInt(), 0, 0, -1, most + 1)
    postInvalidateOnAnimation()
  }

  private fun page(direction: Int): Boolean {
    if (!scroll.hasCards) return false
    val by = max(height / 3f, (height - head - min(foot, 110 * dp)) * .85f)
    val to = (scroll.y + direction * by).coerceIn(0f, scroll.most)
    if (to == scroll.y) return false
    scroller.abortAnimation()
    isFlinging = false
    if (policy.reduced) moveTo(to) else {
      scroller.startScroll(0, scroll.y.roundToInt(), 0, (to - scroll.y).roundToInt(), Duration.Base.millis)
      postInvalidateOnAnimation()
    }
    return true
  }

  override fun canScrollVertically(direction: Int) = if (direction < 0) scroll.y > 0f else scroll.y < scroll.most

  // ---- a frame

  private var canvas: Canvas? = null
  private var lastFrame = 0L
  private var topStretch = 1f
  private var bottomStretch = 1f
  private val painting: () -> Unit = { paint() }
  private val exclusion = Rect()
  private val excluded = Rect()
  private val resting = Runnable { nodes.changed(); tellPlace() }
  private var restedAt = Float.NaN
  private var toldOffset = Float.NaN

  override fun onDraw(canvas: Canvas) {
    val now = clock()
    val seconds = (now - lastFrame).coerceIn(0, 64) / 1000f
    lastFrame = now
    canvas.withClip(0, 0, width, height) { drawFrame(this, now, seconds) }
  }

  private fun drawFrame(canvas: Canvas, now: Long, seconds: Float) {
    canvas.drawColor(colors.surface)
    if (index == null) return painter.paintSkeleton(canvas, columnsFor(), inner, head, height)
    scroll.step(seconds, policy.reduced)
    painter.plan(now, seconds, height)
    val more = scrubber.plan(now, seconds, mode == Mode.Pinch, policy.reduced)
    topStretch = ends[0].advance()
    bottomStretch = ends[1].advance()
    this.canvas = canvas
    frameHook?.draw(painting) ?: paint()
    this.canvas = null
    if (painter.isAnimating || scroll.isMoving || more || !ends[0].isFinished || !ends[1].isFinished) postInvalidateOnAnimation()
    else if (scrubber.wakeIn >= 0) postInvalidateDelayed(scrubber.wakeIn)
    afterFrame()
  }

  private fun paint() {
    val canvas = canvas ?: return
    canvas.withSave {
      if (topStretch != 1f) scale(1f, topStretch)
      if (bottomStretch != 1f) scale(1f, bottomStretch, 0f, height.toFloat())
      val zoom = scroll.zoom
      if (zoom != 1f) scale(zoom, zoom, scroll.focusX, scroll.focusY)
      painter.paint(this)
    }
    scrubber.paint(canvas)
    ends[0].paintGlow(canvas)
    if (!ends[1].isFinished) canvas.withRotation(180f, width / 2f, height / 2f) { ends[1].paintGlow(this) }
  }

  private fun afterFrame() {
    tellOffset()
    if (scroll.y != restedAt) {
      restedAt = scroll.y
      removeCallbacks(resting)
      postDelayed(resting, REST_MS)
    }
    val has = scrubber.exclusion(exclusion)
    if (!has) exclusion.setEmpty()
    if (abs(exclusion.top - excluded.top) > 8 * dp || exclusion.isEmpty != excluded.isEmpty) {
      excluded.set(exclusion)
      systemGestureExclusionRects = if (has) listOf(Rect(exclusion)) else emptyList()
    }
  }

  /** Nothing moves and everything is there, for a benchmark or a test. */
  val isComplete: Boolean get() = painter.isComplete()
  val isResting: Boolean get() = mode == Mode.None && scroller.isFinished && !scroll.isMoving

  // ---- fingers

  private var mode = Mode.None
  private var velocity: VelocityTracker? = null
  private val sheet = SheetDrag(this)
  private var downX = 0f
  private var downY = 0f
  private var lastY = 0f
  private var pressed: Card? = null
  private var pointer = -1
  private var span = 0f
  private var caught = false
  private val pressing = Runnable { pressed?.let { painter.press(it, true); invalidate() } }

  private fun stop() {
    scroller.abortAnimation()
    unpress()
    if (mode == Mode.Pinch) scroll.endPinch()
    if (mode == Mode.Scrub) scrubber.end(clock())
    mode = Mode.None
    sheet.end(0f)
    velocity?.recycle()
    velocity = null
  }

  private fun unpress() {
    removeCallbacks(pressing)
    pressed?.let { painter.press(it, false) }
    pressed = null
    invalidate()
  }

  private fun hitAt(x: Float, y: Float): Card? = scroll.at(if (isRtl) width - x else x, y)?.takeIf { !it.isHeading }

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (hold || !scroll.hasCards) return false
    val tracker = velocity ?: VelocityTracker.obtain().also { velocity = it }
    sheet.track(event, tracker)
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> down(event)
      MotionEvent.ACTION_POINTER_DOWN -> if (mode != Mode.Scrub && event.pointerCount == 2) beginPinch(event)
      MotionEvent.ACTION_MOVE -> move(event)
      MotionEvent.ACTION_POINTER_UP -> pointerUp(event)
      MotionEvent.ACTION_UP -> up(event)
      MotionEvent.ACTION_CANCEL -> stop()
    }
    return true
  }

  private fun down(event: MotionEvent) {
    downX = event.x
    downY = event.y
    lastY = event.y + sheet.offset(event)
    sheet.begin()
    pointer = event.getPointerId(0)
    // A finger that catches what flies past is not a tap.
    caught = !scroller.isFinished && abs(scroller.currVelocity) > config.scaledMinimumFlingVelocity || scroll.isMoving
    scroller.abortAnimation()
    if (scrubber.isOnHandle(event.x, event.y)) {
      mode = Mode.Scrub
      parent?.requestDisallowInterceptTouchEvent(true)
      scrubber.start(event.y)
      invalidate()
      return
    }
    mode = Mode.Press
    pressed = if (caught) null else hitAt(event.x, event.y)
    postDelayed(pressing, PRESS_MS)
  }

  private fun beginPinch(event: MotionEvent) {
    unpress()
    mode = Mode.Pinch
    span = spread(event)
    parent?.requestDisallowInterceptTouchEvent(true)
    sheet.end(0f)
    scroll.beginPinch()
  }

  private fun spread(event: MotionEvent) = max(1f, hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0)))

  private fun move(event: MotionEvent) {
    when (mode) {
      Mode.Scrub -> {
        scrubber.move(event.y)
        invalidate()
      }
      Mode.Pinch -> if (event.pointerCount >= 2) {
        val now = spread(event)
        if (span <= 0f) span = now
        val x = (event.getX(0) + event.getX(1)) / 2
        val y = (event.getY(0) + event.getY(1)) / 2
        val changed = scroll.pinch(now / span, x, y, flags.pinchInForMore, if (isRtl) width.toFloat() else -1f)
        span = now
        if (changed) {
          chosenQuietly(scroll.columns)
          columnsChanged()
        }
        postInvalidateOnAnimation()
      }
      Mode.Press, Mode.Scroll -> {
        val k = event.findPointerIndex(pointer)
        if (k < 0) return
        val y = event.getY(k)
        if (mode == Mode.Press) {
          if (abs(y - downY) <= slop && abs(event.getX(k) - downX) <= slop * 2) return
          unpress()
          if (abs(y - downY) <= slop) return
          mode = Mode.Scroll
          parent?.requestDisallowInterceptTouchEvent(true)
          // It follows from where the finger was when it began to mean this, without a jump.
          lastY = y + sheet.offset(event)
          return
        }
        val at = y + sheet.offset(event)
        drag(lastY - at, event.getX(k))
        lastY = at
      }
      Mode.None -> Unit
    }
  }

  private fun drag(by: Float, x: Float) {
    var left = by
    // What is stretched gives back first.
    if (left > 0 && !ends[0].isFinished) left -= relax(ends[0], left, x) else if (left < 0 && !ends[1].isFinished) left += relax(ends[1], -left, 1 - x / width)
    left = sheet.before(left.toDouble()).toFloat()
    val before = scroll.y
    moveTo(before + left)
    val rest = sheet.after((left - (scroll.y - before)).toDouble()).toFloat()
    if (scroll.most <= 0f && rest < 0 || rest < 0 && scroll.y <= 0f) pull(ends[0], -rest / height, x / width)
    if (rest > 0) pull(ends[1], rest / height, 1 - x / width)
  }

  private fun relax(end: EndStretch, by: Float, x: Float): Float {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0f
    return -end.effect.onPullDistance(-by / height, (x / width).coerceIn(0f, 1f)) * height
  }

  private fun pull(end: EndStretch, by: Float, x: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) end.effect.onPullDistance(by, x.coerceIn(0f, 1f)) else end.effect.onPull(by, x.coerceIn(0f, 1f))
    postInvalidateOnAnimation()
  }

  private fun release() {
    for (end in ends) if (!end.isFinished) end.effect.onRelease()
  }

  private fun pointerUp(event: MotionEvent) {
    if (mode == Mode.Pinch) {
      if (event.pointerCount > 2) {
        // Of three fingers one left: the spread is between the two that stay from now on.
        span = 0f
        return
      }
      scroll.endPinch()
      // The finger that stays does not scroll: it was put there to pinch.
      mode = Mode.None
      postInvalidateOnAnimation()
      return
    }
    if (event.getPointerId(event.actionIndex) == pointer) {
      val other = if (event.actionIndex == 0) 1 else 0
      pointer = event.getPointerId(other)
      lastY = event.getY(other) + sheet.offset(event)
      velocity?.clear()
    }
  }

  private fun up(event: MotionEvent) {
    when (mode) {
      Mode.Scrub -> scrubber.end(clock())
      Mode.Press -> pressed?.let { card ->
        removeCallbacks(pressing)
        // Too short to see it still dips.
        painter.press(card, true)
        performClick()
        open(card, event.x, event.y)
      }
      Mode.Scroll -> {
        val tracker = velocity
        tracker?.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
        val speed = -(tracker?.getYVelocity(pointer) ?: 0f)
        if (!sheet.end(speed) && abs(speed) > config.scaledMinimumFlingVelocity && scroll.most > 0f) fling(speed)
      }
      Mode.Pinch -> scroll.endPinch()
      Mode.None -> Unit
    }
    sheet.end(0f)
    release()
    unpress()
    mode = Mode.None
    velocity?.recycle()
    velocity = null
    postInvalidateOnAnimation()
  }

  override fun performClick(): Boolean {
    super.performClick()
    return true
  }

  private fun open(card: Card, x: Float, y: Float) {
    val k = scroll.places?.indexOf(card.key) ?: return
    val entry = painter.entryAt(k, x, y)
    play(Haptic.Tick)
    listener.onOpen(if (entry >= 0) entry else card.span.start, x, y)
  }

  /** From a screen reader or the keyboard: [position] is the card's own, or of a bar on it. */
  internal fun openFrom(card: Card, position: Int) {
    val k = scroll.places?.indexOf(card.key) ?: return
    play(Haptic.Tick)
    listener.onOpen(position, painter.left(k) + card.w / 2, painter.top(k) + card.h / 2)
  }

  override fun onGenericMotionEvent(event: MotionEvent): Boolean {
    if (event.actionMasked != MotionEvent.ACTION_SCROLL || !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) || hold) return super.onGenericMotionEvent(event)
    val by = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
    if (by == 0f) return super.onGenericMotionEvent(event)
    if (event.metaState and KeyEvent.META_CTRL_ON != 0) return stepColumns(if (by > 0) -1 else 1)
    scroller.abortAnimation()
    moveTo(scroll.y - by * config.scaledVerticalScrollFactor)
    return true
  }

  // ---- keys and screen readers

  override fun dispatchHoverEvent(event: MotionEvent) = nodes.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

  override fun dispatchKeyEvent(event: KeyEvent) = nodes.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

  override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
    super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    nodes.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE -> page(if (event.isShiftPressed) -1 else 1)
    KeyEvent.KEYCODE_PAGE_UP -> page(-1)
    KeyEvent.KEYCODE_DPAD_DOWN -> page(1)
    KeyEvent.KEYCODE_DPAD_UP -> page(-1)
    KeyEvent.KEYCODE_MOVE_HOME -> scroll.hasCards.also { if (it) moveTo(0f) }
    KeyEvent.KEYCODE_MOVE_END -> scroll.hasCards.also { if (it) moveTo(scroll.most) }
    KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> stepColumns(-1)
    KeyEvent.KEYCODE_MINUS -> stepColumns(1)
    else -> super.onKeyDown(keyCode, event)
  }

  override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, android.R.id.accessibilityActionScrollDown -> page(1)
    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollUp -> page(-1)
    else -> super.performAccessibilityAction(action, arguments)
  }

  /** Puts a card that is only partly seen into view, for what moves focus to it. */
  internal fun reveal(card: Card) {
    val top = card.y - scroll.y
    if (top < head) moveTo(card.y - head) else if (top + card.h > height - foot) moveTo(card.y + card.h - height + foot)
  }

  internal fun ended() = clock()

  internal fun scrubTo(fraction: Float) {
    list.scrubTo(fraction)
    scrubber.moved(clock())
  }

  // ---- the cards as something to scrub

  private inner class CardsScrubbed : Scrubbed {
    private var said: ScrubMark? = null
    override val isScrubbable get() = scroll.hasCards && scroll.most > scroll.viewport * .6f
    override val isFree get() = mode != Mode.Pinch
    override val fraction get() = scroll.fraction

    override val mark: ScrubMark?
      get() {
        val span = scroll.first()?.span ?: return null
        val words = words ?: return null
        val key = if (yearly) span.year else span.month
        said?.let { if (it.key == key) return it }
        return (if (yearly) ScrubMark(key, span.year, words.year(span.year)) else ScrubMark(key, span.year, words.month(span), words.year(span.year))).also { said = it }
      }

    override fun scrubTo(fraction: Float) = moveTo(fraction * scroll.most)

    override fun step(by: Int) {
      val places = scroll.places ?: return
      val from = scroll.first() ?: return
      var k = places.indexOf(from.key) + by
      while (k in places.cards.indices && places.cards[k].isHeading) k += by
      if (k in places.cards.indices) moveTo(scroll.placeOf(places.cards[k].span.start).let { if (it == scroll.y) places.cards[k].y - head else it })
    }

    override fun ribbon(parts: Int): IntArray {
      val places = scroll.places
      val snapshot = scroll.index?.snapshot
      if (places == null || snapshot == null || snapshot.size == 0) return IntArray(parts)
      // Over the scroll range, as the years are: what is read under the header when the handle is there.
      val range = max(1f, scroll.most)
      return IntArray(parts) { k ->
        val from = positionAt(places, head + range * k / parts)
        val to = positionAt(places, if (k == parts - 1) places.bottom else head + range * (k + 1) / parts)
        strongest(snapshot.colors, min(from, to), max(from, to))
      }
    }

    private fun positionAt(places: CardPlaces, y: Float): Int {
      var k = places.firstEndingAfter(y)
      while (k < places.cards.size && places.cards[k].isHeading) k++
      val card = places.cards.getOrNull(k) ?: return scroll.index!!.snapshot.size - 1
      return card.span.start + (((y - card.y) / card.h).coerceIn(0f, .999f) * card.span.count).toInt()
    }

    private fun strongest(colors: IntArray, from: Int, to: Int): Int {
      var best = 0
      var most = -1f
      for (i in from..to step max(1, (to - from) / 24)) {
        val strength = if (colors[i] == 0) -1f else Shades.strength(colors[i])
        if (strength > most) {
          most = strength
          best = colors[i]
        }
      }
      return if (best == 0) 0 else Shades.ribbon(best)
    }

    override fun years(): List<ScrubYear> {
      val words = words ?: return emptyList()
      val out = ArrayList<ScrubYear>()
      var year = Int.MIN_VALUE
      for (card in scroll.places?.cards.orEmpty()) if (card.span.year != year) {
        year = card.span.year
        out += ScrubYear(words.year(year), (card.y - head) / max(1f, scroll.most))
      }
      return out
    }
  }

  private companion object {
    const val REST_MS = 150L

    /** Covered for this long, its pictures go. */
    const val KEPT_MS = 10_000L

    /** A press inside a scroller begins once the finger rests. */
    const val PRESS_MS = 70L
  }
}
