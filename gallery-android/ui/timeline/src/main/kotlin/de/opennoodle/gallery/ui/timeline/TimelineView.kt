package de.opennoodle.gallery.ui.timeline

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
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
import android.widget.EdgeEffect
import android.widget.OverScroller
import androidx.core.graphics.withClip
import androidx.core.graphics.withRotation
import androidx.core.view.ViewCompat
import androidx.core.widget.EdgeEffectCompat
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.timeline.scrub.ScrubColors
import de.opennoodle.gallery.ui.timeline.scrub.ScrubTrackArea
import de.opennoodle.gallery.ui.timeline.scrub.Scrubber
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Where a photo is on screen, for what flies out of it and back. */
interface PhotoPlaces {
  /** In the window; null when it cannot be seen. */
  fun rectOf(row: RowKey): RectF?

  /** Scrolls it into view when it is not, without motion. False when it is not here. */
  fun reveal(row: RowKey): Boolean

  /** Corners of a photo here, in pixels. */
  val corner: Float

  /** The cell that stays empty while its photo is elsewhere. */
  var hidden: RowKey?
}

/** What the grid tells whoever shows it. Main thread. */
interface GridListener {
  fun onOpen(position: Int) = Unit

  /** A finger rests on it: time to get ready what opens. */
  fun onPress(position: Int) = Unit

  /** It moved by [by] pixels and is [offset] from the top. Only what the user did. */
  fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = Unit

  /** The first and the last photo on screen. */
  fun onRange(first: Int, last: Int) = Unit

  /** At rest at another level. */
  fun onLevel(level: Int) = Unit

  /** A list that fits on a screen opened at [level], not at the one asked for. Nobody chose it: it is not a level to keep. */
  fun onOpenedAt(level: Int) = Unit

  /** Where what is above the photos ends, in pixels of the view. */
  fun onEdge(edge: Float) = Unit

  /** [isAtTop]: scrolled to within 24 dp of the very top. [isUnder]: photos are scrolled under the page's title. */
  fun onTop(isAtTop: Boolean, isUnder: Boolean) = Unit

  /** The first screen of photos is there, as sharp as it gets. Once per list that is shown for the first time. */
  fun onShown() = Unit

  /** Photos on screen changed: where they are, or which. */
  fun onMoved() = Unit
}

/** Draws inside [draw], so that a benchmark can count what drawing makes. */
fun interface FrameHook {
  fun draw(body: () -> Unit)
}

/**
 * The photos of a timeline: two-finger zoom, scrolling, selecting, the scrubber. What is where is [GridModel]'s, what it looks like
 * [GridPainter]'s; here are the fingers, keys, frames and what a screen reader finds ([GridNodes]).
 */
@SuppressLint("ViewConstructor")
class TimelineView(context: Context, private val fontScale: Float = context.resources.configuration.fontScale) : View(context), PhotoPlaces {
  private enum class Mode { None, Press, Scroll, Pinch, Select, Scrub }

  private val dp = resources.displayMetrics.density
  private val config = ViewConfiguration.get(context)
  private val slop = config.scaledTouchSlop

  var listener: GridListener = object : GridListener {}
  var frameHook: FrameHook? = null
  var play: (Haptic) -> Unit = {}

  /** Uptime in milliseconds. A test's own. */
  var clock: () -> Long = SystemClock::uptimeMillis

  val model = GridModel(
    reduced = { painter.policy.reduced },
    isReady = { painter.isReady(it) },
    onLevel = { play(Haptic.Tick) },
  )
  internal val painter: GridPainter = GridPainter(model, dp, fontScale)
  private val scrubArea = ScrubTrackArea()
  private val scrubbed = GridScrubbed(model, { words }) { moveTo(it, byUser = false) }
  internal val scrubber = Scrubber(scrubArea, scrubbed, dp, fontScale) { play(it) }
  internal val nodes = GridNodes(this)

  init {
    isFocusable = true
    defaultFocusHighlightEnabled = false
    // Before anything else of its own would be found: the photos in it are.
    ViewCompat.setAccessibilityDelegate(this, nodes)
  }

  // ---- what it shows

  var pictures: GridPictures?
    get() = painter.pictures
    set(value) {
      if (painter.pictures === value) return
      painter.pictures?.onReady = {}
      painter.pictures = value
      if (isAttachedToWindow) value?.onReady = wake
      painter.hold = hold
      invalidate()
    }

  var facts: FactsLoader?
    get() = painter.facts
    set(value) {
      painter.facts = value
      invalidate()
    }

  var selection: GridSelection
    get() = painter.selection
    set(value) {
      painter.selection = value
      invalidate()
    }

  var uploads: TileUploads
    get() = painter.uploads
    set(value) {
      painter.uploads = value
      invalidate()
    }

  var rules: MarkRules
    get() = painter.rules
    set(value) {
      painter.rules = value
      invalidate()
    }

  var words: GridWords? = null
    set(value) {
      field = value
      painter.words = value
      painter.forget()
      resetScrubber()
      nodes.changed()
      invalidate()
    }

  var policy: MotionPolicy
    get() = painter.policy
    set(value) {
      painter.policy = value
      invalidate()
    }

  var colors: GridColors
    get() = painter.colors
    set(value) {
      painter.colors = value
      scrubber.colors = ScrubColors(value.ink, value.surface, value.chip, value.chipMuted)
      invalidate()
    }

  var isSelectable = true

  /** Scrolled, the photos show blurred and darkened under the title. */
  var seeThroughTop = false
    set(value) {
      if (field == value) return
      field = value
      invalidate()
    }
  private val seeThrough = SeeThroughTop(dp)
  private val paintGrid: (Canvas) -> Unit = { painter.paint(it, frameAt) }

  /** For tests: as a finger would. */
  internal fun moveBy(by: Double) = moveTo(model.scroll + by, byUser = true)

  var isSmoothScrubbing: Boolean
    get() = scrubbed.isSmooth
    set(value) {
      scrubbed.isSmooth = value
    }

  /** Photos are ordered by the day they were taken. */
  var hasScrubber: Boolean
    get() = scrubbed.isOffered
    set(value) {
      scrubbed.isOffered = value
      invalidate()
    }

  /** While the page flies in, nothing is asked for or decoded. */
  var hold = false
    set(value) {
      field = value
      painter.hold = value
      invalidate()
    }

  override var hidden: RowKey?
    get() = painter.hidden
    set(value) {
      painter.hidden = value
      invalidate()
    }

  private var topInset = 0f
  private var bottomInset = 0f
  private var head = 0f
  private var foot = 0f
  private var lane = 0f

  /**
   * What lies over it, in pixels: bars of the system, a header, a bar below the photos. [lane] is what is pinned above the first
   * photo and rides on them, below the header.
   */
  fun setRoom(topInset: Float, bottomInset: Float, head: Float, foot: Float, lane: Float = 0f) {
    if (this.topInset == topInset && this.bottomInset == bottomInset && this.head == head && this.foot == foot && this.lane == lane) return
    this.topInset = topInset
    this.bottomInset = bottomInset
    this.head = head
    this.foot = foot
    this.lane = lane
    remeasure()
  }

  fun setStyle(style: GridStyle) {
    if (style == model.style) return
    model.restyle(style)
    layoutChanged()
  }

  /** Right to left. The page's direction, which need not be the device's. */
  var isRtl: Boolean = resources.configuration.layoutDirection == LAYOUT_DIRECTION_RTL
    set(value) {
      if (field == value) return
      field = value
      remeasure()
    }

  private fun remeasure() {
    model.resize(GridMetrics(width, height, dp, topInset, bottomInset, head + lane, foot, isRtl, GridPainter.textScale(fontScale), lane))
    // From where the header ends to where the bar begins. At the top the memories stand there: the scrubber goes over them, drawn
    // above them by the host's [ScrubberLayer].
    scrubArea.set(width, height, model.metrics.photosFrom, model.metrics.photosTo, isRtl, Scrubber.INSET * dp)
    waiting?.let { (snapshot, anchor) -> if (model.isLaidOut) place(snapshot, anchor) }
    layoutChanged()
  }

  private fun layoutChanged() {
    scroller.abortAnimation()
    painter.forget()
    resetScrubber()
    restedAt = Double.NaN
    rangeFirst = -1
    nodes.changed()
    reportEdge()
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, oldWidth: Int, oldHeight: Int) = remeasure()

  /** Nothing is known yet: the skeleton. */
  val isEmpty: Boolean get() = model.size == 0

  var isLoading = true
    private set
  private var waiting: Pair<IndexSnapshot, TimelineAnchor?>? = null

  /** What came while two fingers held a photo. */
  private var pending: IndexSnapshot? = null

  /** Where it was when the list went, as when it is read anew. */
  private var left: TimelineAnchor? = null

  /** What to keep to come back here. */
  val anchor: TimelineAnchor? get() = if (model.hasPhotos) model.anchor() else waiting?.second ?: left

  /**
   * The list as it is now; null while it is not known. The first one comes in with a wave, where [anchor] says it was before; a
   * changed one moves to its places; [afresh] is another list, which starts at the top.
   */
  fun submit(snapshot: IndexSnapshot?, anchor: TimelineAnchor? = null, afresh: Boolean = false, wave: Boolean = false, fit: Boolean = false) {
    if (fit) fitting = true
    val before = model.snapshot
    if (snapshot === before && snapshot != null) return
    isLoading = snapshot == null
    pending = null
    if (model.hasPhotos && (snapshot == null || snapshot.size == 0)) left = model.anchor()
    if (afresh) left = null
    if (snapshot == null || before == null || afresh || before.size == 0) {
      val at = anchor ?: left
      if (snapshot != null && !model.isLaidOut) {
        waiting = snapshot to at
        model.show(snapshot)
        return
      }
      place(snapshot, at)
      if (snapshot != null && snapshot.size > 0) left = null
      if (wave && snapshot != null && snapshot.size > 0) painter.wave(clock())
      return
    }
    // Nobody's fingers are on a photo that moves: the list changes when they have let go.
    if (isZoomOn) {
      pending = snapshot
      landPending()
      return
    }
    if (snapshot.hasSamePlaces(before)) {
      model.retile(snapshot)
      pictures?.let {
        it.pages.indexChanged()
        it.tiles.indexChanged()
        it.wholesMade?.indexChanged()
      }
      nodes.contentChanged()
    } else if (snapshot.grows(before)) {
      // Photos after the end, as a search reads its pages: nothing that is there moves, and a fling goes on untouched. Moving them to
      // the same places held them where they had been on the screen while the list went on under them.
      model.swap(snapshot)
      pictures?.let {
        it.pages.indexChanged()
        it.tiles.indexChanged()
        it.wholesMade?.indexChanged()
      }
      resetScrubber()
      rangeFirst = -1
      nodes.listChanged(before, snapshot)
    } else {
      painter.remember(clock())
      // A fling goes on as fast as it was, from where the same photos are now.
      val speed = if (scroller.isFinished) 0f else scroller.currVelocity * if (scroller.finalY >= scroller.currY) 1 else -1
      scroller.abortAnimation()
      if (mode == Mode.Press) pressed(-1)
      val anchor = if (mode == Mode.Select && selectFrom in 0 until before.size) before.anchorAt(selectFrom, 0) else null
      model.swap(snapshot)
      if (anchor != null && snapshot.size > 0) {
        selectFrom = snapshot.positionOf(anchor, before)
        selectTo = -1
      }
      if (speed != 0f && abs(speed) > config.scaledMinimumFlingVelocity) fling(speed)
      painter.startReflow()
      resetScrubber()
      restedAt = Double.NaN
      rangeFirst = -1
      nodes.listChanged(before, snapshot)
    }
    reportEdge()
    invalidate()
  }

  /** Changes where a list that is not laid out yet will be. False: there is none. */
  internal fun land(anchor: TimelineAnchor): Boolean {
    waiting = (waiting ?: return false).first to anchor
    return true
  }

  /** The first photos of the list are still to come: if they fit on a screen with days, they open there. */
  private var fitting = false

  private fun place(snapshot: IndexSnapshot?, anchor: TimelineAnchor?) {
    waiting = null
    model.show(snapshot, anchor)
    if (fitting && model.hasPhotos) {
      fitting = false
      val level = model.openingLevel()
      if (level != model.settled) {
        model.snapTo(level)
        settledLevel = level
        listener.onOpenedAt(level)
      }
    }
    painter.jumped()
    layoutChanged()
  }

  fun wave() {
    painter.wave(clock())
    invalidate()
  }

  private val wake: () -> Unit = { postInvalidateOnAnimation() }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    pictures?.onReady = wake
    restedAt = Double.NaN
  }

  override fun onDetachedFromWindow() {
    if (pictures?.onReady === wake) pictures?.onReady = {}
    if (model.isZooming) model.endZoom()
    scrubber.end(clock())
    painter.dropGhosts()
    removeCallbacks(rest)
    removeCallbacks(longPress)
    removeCallbacks(resting)
    removeCallbacks(landing)
    mode = Mode.None
    zoomedUntil = 0
    applyPending()
    super.onDetachedFromWindow()
  }

  // ---- places of photos

  private val windowAt = IntArray(2)

  fun rectOf(position: Int): RectF? {
    if (!model.hasPhotos || position !in 0 until model.size) return null
    val layout = model.layout()
    val x = layout.left(position)
    val y = (layout.top(position) - model.scroll).toFloat()
    val tall = layout.cellHeight(position)
    if (y + tall < 0 || y > height) return null
    getLocationInWindow(windowAt)
    return RectF(x + windowAt[0], y + windowAt[1], x + layout.cell + windowAt[0], y + tall + windowAt[1])
  }

  override fun rectOf(row: RowKey): RectF? = model.snapshot?.positionOf(row)?.let(::rectOf)

  override fun reveal(row: RowKey): Boolean {
    val position = model.snapshot?.positionOf(row) ?: return false
    if (position < 0) return false
    reveal(position)
    return true
  }

  fun reveal(position: Int) {
    if (model.reveal(position)) scrolledBySelf()
  }

  /** Puts [anchor]'s photo back where it stood. False: it is not in the list. */
  internal fun stand(anchor: TimelineAnchor): Boolean {
    scroller.abortAnimation()
    painter.finishReflow()
    if (!model.stand(anchor)) return false
    scrolledBySelf()
    return true
  }

  /** Puts a photo under the header, as after a tap on its month. */
  fun jumpTo(position: Int) {
    scroller.abortAnimation()
    painter.finishReflow()
    model.jumpTo(position)
    scrolledBySelf()
  }

  private fun resetScrubber() {
    scrubbed.forget()
    scrubber.reset()
  }

  private fun scrolledBySelf() {
    painter.jumped()
    resetScrubber()
    reportEdge()
    listener.onScrolled(0f, model.scroll.toFloat(), false)
    listener.onMoved()
    invalidate()
  }

  override val corner: Float get() = if (model.hasPhotos) painter.radius(model.layout().cell) else 8 * dp

  /** Where the scrubber's handle is and its track ends. */
  val handleY: Float get() = scrubber.handleY
  internal val scrubbedFraction: Float get() = scrubbed.fraction
  val scrubTop: Float get() = scrubArea.top
  val scrubBottom: Float get() = scrubArea.bottom

  /** Every photo on screen is as sharp as it gets. */
  val isComplete: Boolean get() = painter.isComplete()

  val isResting: Boolean get() = mode == Mode.None && scroller.isFinished && !model.isZooming

  // ---- zooming without fingers

  val canZoomIn: Boolean get() = model.nearest() > 0
  val canZoomOut: Boolean get() = model.nearest() < Levels.last

  fun zoomIn() = zoomTo(model.nearest() - 1)
  fun zoomOut() = zoomTo(model.nearest() + 1)

  fun zoomTo(level: Int, x: Float = width / 2f, y: Float = height * .45f) {
    if (!model.hasPhotos) return snapTo(level)
    scroller.abortAnimation()
    painter.finishReflow()
    model.zoomTo(level.coerceIn(0, Levels.last), x, y)
    if (!model.isZooming) zoomEnded()
    invalidate()
  }

  /** Without any movement. */
  fun snapTo(level: Int) {
    if (level == model.settled && !model.isZooming) return
    model.snapTo(level.coerceIn(0, Levels.last))
    settledLevel = model.settled
    layoutChanged()
  }

  private var settledLevel = model.settled
  private var wasZooming = false

  private fun zoomEnded() {
    painter.zoomEnded(clock())
    resetScrubber()
    restedAt = Double.NaN
    rangeFirst = -1
    if (settledLevel != model.settled) {
      settledLevel = model.settled
      listener.onLevel(settledLevel)
    }
    if (throwAfter != 0f && abs(throwAfter) > config.scaledMinimumFlingVelocity) fling(throwAfter)
    throwAfter = 0f
    nodes.changed()
    zoomedUntil = clock() + CALM_MS
    landPending()
  }

  // The pictures of a level come with its zoom; a changed list would have the GPU make most of them once more at the same time.
  private var zoomedUntil = 0L
  private val isZoomOn get() = model.isZooming || mode == Mode.Pinch || clock() < zoomedUntil
  private val landing: Runnable = Runnable { applyPending() }

  private fun landPending() {
    removeCallbacks(landing)
    if (pending != null && !model.isZooming && mode != Mode.Pinch) postDelayed(landing, max(0L, zoomedUntil - clock()))
  }

  private fun applyPending() {
    val next = pending ?: return
    if (isZoomOn) return landPending()
    pending = null
    submit(next)
  }

  // ---- scrolling

  private val scroller = OverScroller(context)
  private val glowTop = EdgeEffect(context)
  private val glowBottom = EdgeEffect(context)
  private var throwAfter = 0f

  private fun moveTo(y: Double, byUser: Boolean) {
    val by = model.scrollTo(y)
    if (by != 0.0) {
      scrubber.moved(clock())
      pictures?.pages?.prepare(emptyList())
      reportEdge()
      listener.onMoved()
    }
    if (byUser) listener.onScrolled(by.toFloat(), model.scroll.toFloat(), model.scroll >= model.maxScroll() - 4 * dp)
    postInvalidateOnAnimation()
  }

  private fun fling(velocity: Float) {
    scroller.fling(0, model.scroll.toInt(), 0, velocity.toInt(), 0, 0, 0, model.maxScroll().toInt())
    postInvalidateOnAnimation()
  }

  fun scrollToTop() {
    if (!model.hasPhotos) return
    if (model.isZooming) {
      model.endZoom()
      zoomEnded()
    }
    if (model.scroll > height * 3) {
      model.scrollTo(height * 3.0)
      model.closeUp()
    }
    scroller.abortAnimation()
    if (painter.policy.reduced) return moveTo(0.0, byUser = true)
    scroller.startScroll(0, model.scroll.toInt(), 0, -model.scroll.toInt(), Duration.Slow.millis)
    postInvalidateOnAnimation()
  }

  private fun scrollPage(direction: Int): Boolean {
    if (!model.hasPhotos) return false
    val page = height - model.metrics.readFrom - min(foot, 110 * dp) - model.layout().pitch
    val before = model.scroll
    if (painter.policy.reduced) {
      moveTo(before + direction * max(page, height / 3f), byUser = true)
      return model.scroll != before
    }
    val to = (before + direction * max(page, height / 3f)).coerceIn(0.0, model.maxScroll())
    if (to == before) return false
    scroller.abortAnimation()
    scroller.startScroll(0, before.toInt(), 0, (to - before).toInt(), Duration.Base.millis)
    postInvalidateOnAnimation()
    return true
  }

  override fun computeScroll() {
    if (!model.hasPhotos || !scroller.computeScrollOffset()) return
    val before = model.scroll
    val max = model.maxScroll()
    moveTo(scroller.currY.toDouble(), byUser = true)
    if (model.scroll <= 0 && before > 0 && glowTop.isFinished) glowTop.onAbsorb(scroller.currVelocity.toInt())
    if (model.scroll >= max && before < max && glowBottom.isFinished) glowBottom.onAbsorb(scroller.currVelocity.toInt())
    // The system picks the refresh rate by how fast the content moves.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) frameContentVelocity = scroller.currVelocity
    postInvalidateOnAnimation()
  }

  override fun draw(canvas: Canvas) {
    super.draw(canvas)
    var more = false
    if (!glowTop.isFinished) {
      glowTop.setSize(width, height)
      more = glowTop.draw(canvas)
    }
    if (!glowBottom.isFinished) {
      glowBottom.setSize(width, height)
      canvas.withRotation(180f, width / 2f, height / 2f) { more = glowBottom.draw(this) || more }
    }
    if (more) postInvalidateOnAnimation()
  }

  // ---- a frame

  private var canvas: Canvas? = null
  private var frameAt = 0L
  private var lastFrame = 0L
  private val painting: () -> Unit = { paint() }

  override fun onDraw(canvas: Canvas) {
    val now = clock()
    // Nothing of the grid leaves its own area, whatever is beside it.
    canvas.withClip(0, 0, width, height) { frame(this, now) }
  }

  private fun frame(canvas: Canvas, now: Long) {
    if (model.hasPhotos && pictures != null) {
      painter.isPreparing = isPrepared
      painter.isScrubbing = mode == Mode.Scrub
      painter.plan(now)
      val seconds = ((now - lastFrame).coerceIn(0, 64)) / 1000f
      val seeing = seeThrough.step(seconds, seeThroughTop && model.scroll > SeeThroughTop.UNDER)
      val more = scrubber.plan(now, seconds, model.isZooming || selection.size > 0, painter.policy.reduced) || seeing
      lastFrame = now
      if (wasZooming && !model.isZooming) zoomEnded()
      wasZooming = model.isZooming
      frameAt = now
      this.canvas = canvas
      frameHook?.draw(painting) ?: paint()
      this.canvas = null
      if (painter.isAnimating || more) postInvalidateOnAnimation()
      else if (scrubber.wakeIn >= 0) postInvalidateDelayed(scrubber.wakeIn)
      afterFrame()
    } else if (isLoading) {
      painter.paintSkeleton(canvas)
    }
  }

  private fun paint() {
    val canvas = canvas ?: return
    if (seeThrough.shown > 0f) seeThrough.paint(canvas, width, height, topInset, model.metrics.photosFrom, paintGrid) else painter.paint(canvas, frameAt)
    if (scrubberLayer == null) scrubber.paint(canvas)
  }

  /** Where the scrubber is drawn when something lies over the grid, such as the memories: above it. Null: the grid draws it. */
  internal var scrubberLayer: View? = null

  /** The scrubber as this frame planned it, on [scrubberLayer]'s canvas, which lies exactly over the grid. */
  internal fun paintScrubber(canvas: Canvas) {
    if (model.hasPhotos && pictures != null) scrubber.paint(canvas)
  }

  // Whatever redraws the grid redraws the scrubber above it too, in the same frame.
  override fun invalidate() {
    super.invalidate()
    scrubberLayer?.invalidate()
  }

  private var reportedEdge = Float.NaN
  private var rangeFirst = -1
  private var rangeLast = -1
  private val exclusion = Rect()
  private val excluded = Rect()
  private val ranges: Runnable = Runnable { if (rangeFirst in 0 until model.size) listener.onRange(rangeFirst, min(rangeLast, model.size - 1)) }

  private var reportedTop = -1

  private fun reportEdge() {
    val top = (if (model.scroll < AT_TOP_DP * model.metrics.dp) 1 else 0) + (if (model.scroll > SeeThroughTop.UNDER) 2 else 0)
    if (top != reportedTop) {
      reportedTop = top
      listener.onTop(top and 1 != 0, top and 2 != 0)
    }
    val edge = if (model.isZooming) model.edge else model.headEnd
    if (edge == reportedEdge) return
    reportedEdge = edge
    listener.onEdge(edge)
  }

  private var toldShown = false

  private fun afterFrame() {
    reportEdge()
    if (!toldShown && painter.lastSeen >= 0 && painter.isComplete()) {
      toldShown = true
      listener.onShown()
    }
    if (model.isZooming) return
    val first = model.topPosition()
    val last = model.bottomPosition()
    if (first != rangeFirst || last != rangeLast) {
      rangeFirst = first
      rangeLast = last
      removeCallbacks(ranges)
      post(ranges)
    }
    if (model.scroll != restedAt) {
      restedAt = model.scroll
      restTries = 0
      removeCallbacks(rest)
      postDelayed(rest, REST_MS)
    }
    val has = scrubber.exclusion(exclusion)
    if (!has) exclusion.setEmpty()
    if (abs(exclusion.top - excluded.top) > 8 * dp || exclusion.isEmpty != excluded.isEmpty) {
      excluded.set(exclusion)
      systemGestureExclusionRects = if (has) listOf(Rect(exclusion)) else emptyList()
    }
  }

  // ---- at rest

  private var restedAt = Double.NaN
  private var restTries = 0
  private val rest: Runnable = Runnable { rested() }
  private val resting: Runnable = Runnable { nodes.changed() }

  /** Nothing moves: the first row straightens, and small pictures of the next level are made ready. */
  private fun rested() {
    val snapshot = model.snapshot ?: return
    if (!model.hasPhotos || model.isZooming || model.scroll != restedAt) return
    val busy = mode != Mode.None || !scroller.isFinished || hold || painter.isReflowing || model.isFading || isPrepared
    if (!busy && model.straighten()) {
      resetScrubber()
      rangeFirst = -1
      nodes.changed()
      invalidate()
    }
    // What is on screen comes first.
    if (busy || !painter.isComplete()) {
      if (isShown && restTries++ < REST_TRIES) postDelayed(rest, REST_AGAIN_MS)
      return
    }
    nodes.changed()
    // Pictures of the other kind of level have had their time.
    if (model.settled >= Levels.PAGED) {
      painter.isShedding = true
      invalidate()
    }
    if (model.settled == Levels.last) return
    val mid = model.layout().at(width / 2f, model.scroll + height * .45, false)
    val next = model.layout(model.settled + 1)
    val n = (height / next.pitch + 2).toInt() * next.cols
    // Nearest first.
    val rows = ArrayList<RowKey>(n)
    for (k in 0..n / 2) {
      if (mid + k < snapshot.size) rows += snapshot.key(mid + k)
      if (k > 0 && mid - k >= 0) rows += snapshot.key(mid - k)
    }
    pictures?.pages?.prepare(rows)
  }

  // ---- two fingers. Not ScaleGestureDetector: it ends the pinch when they come closer than 27 mm.

  private var one = -1
  private var other = -1
  private var span = 0f
  private var grown = false
  private var isPrepared = false

  private fun midX(e: MotionEvent) = (e.getX(e.findPointerIndex(one)) + e.getX(e.findPointerIndex(other))) / 2
  private fun midY(e: MotionEvent) = (e.getY(e.findPointerIndex(one)) + e.getY(e.findPointerIndex(other))) / 2

  private fun spanOf(e: MotionEvent): Float {
    val a = e.findPointerIndex(one)
    val b = e.findPointerIndex(other)
    return hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b))
  }

  private fun twoFingers(e: MotionEvent) {
    when (e.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        one = -1
        other = -1
        // What is made ready while nothing moves waits until nothing does again.
        pictures?.pages?.prepare(emptyList())
        restedAt = Double.NaN
      }
      MotionEvent.ACTION_POINTER_DOWN -> if (other < 0 && mode != Mode.Scrub && mode != Mode.Select) {
        val k = if (e.actionIndex == 0) 1 else 0
        one = e.getPointerId(k)
        other = e.getPointerId(e.actionIndex)
        span = spanOf(e)
        grown = false
        // Two fingers are never a tap or a hold.
        if (mode == Mode.Press) pressed(-1)
        if (!model.isZooming) {
          // Time to decode what comes next, before the fingers have moved far enough to mean it.
          model.prepareZoom(midX(e), midY(e))
          isPrepared = true
          postInvalidateOnAnimation()
        }
      }
      MotionEvent.ACTION_MOVE -> if (other >= 0) {
        val now = spanOf(e)
        if (!grown) {
          if (mode == Mode.Scrub || mode == Mode.Select || abs(now - span) <= slop) return
          grown = true
          pressed(-1)
          mode = Mode.Pinch
          parent?.requestDisallowInterceptTouchEvent(true)
          scroller.abortAnimation()
          glowTop.onRelease()
          glowBottom.onRelease()
          throwAfter = 0f
          sheet.end(0f)
          painter.finishReflow()
          pictures?.pages?.prepare(emptyList())
          model.pinchBegin(midX(e), midY(e), now)
        }
        model.pinchTrack(midX(e), midY(e), now, e.eventTime)
        postInvalidateOnAnimation()
      }
      MotionEvent.ACTION_POINTER_UP -> {
        val id = e.getPointerId(e.actionIndex)
        if (id == one || id == other) lift(e.eventTime, cancelled = false)
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lift(e.eventTime, e.actionMasked == MotionEvent.ACTION_CANCEL)
    }
  }

  private fun lift(time: Long, cancelled: Boolean) {
    val was = grown && other >= 0
    one = -1
    other = -1
    grown = false
    isPrepared = false
    if (was) {
      model.pinchEnd(time, cancelled)
      if (!model.isZooming) {
        wasZooming = false
        zoomEnded()
      }
      postInvalidateOnAnimation()
    }
  }

  // ---- one finger

  private var mode = Mode.None
  private var pressedAt = -1
  private var pressedHead = -1
  private var pressedChip = -1

  /** The finger came down on a grid at rest: a tap there may zoom in. */
  private var tapMayZoom = false
  private var downX = 0f
  private var downY = 0f
  private var lastX = 0f
  private var lastY = 0f
  private var lastScrollY = 0f
  private var tracker: VelocityTracker? = null
  private val sheet = SheetDrag(this)
  private var selectFrom = -1
  private var selectTo = -1

  private fun pressed(position: Int) {
    pressedAt = position
    painter.press(position, clock())
    if (position < 0) {
      pressedHead = -1
      pressedChip = -1
      removeCallbacks(longPress)
      removeCallbacks(preload)
    }
  }

  private val preload = Runnable { if (mode == Mode.Press && pressedAt >= 0) listener.onPress(pressedAt) }

  /** The host takes over a touch that began on what is above the photos. */
  internal fun takeOver(e: MotionEvent) {
    onTouchEvent(e)
    pressed(-1)
  }

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (!model.hasPhotos) return false
    twoFingers(e)
    val velocity = tracker ?: VelocityTracker.obtain().also { tracker = it }
    sheet.track(e, velocity)
    when (e.actionMasked) {
      MotionEvent.ACTION_DOWN -> down(e)
      MotionEvent.ACTION_POINTER_UP -> {
        // The finger that stays does not make the list jump.
        val k = if (e.actionIndex == 0) 1 else 0
        rememberPointer(e, k)
      }
      MotionEvent.ACTION_MOVE -> moved(e)
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> up(e, velocity)
    }
    return true
  }

  private fun rememberPointer(e: MotionEvent, index: Int = 0) {
    lastX = e.getX(index)
    lastY = e.getY(index)
    lastScrollY = lastY + sheet.offset(e)
  }

  private fun down(e: MotionEvent) {
    downX = e.x
    downY = e.y
    rememberPointer(e)
    painter.cursor = -1
    sheet.begin()
    val wasMoving = !scroller.isFinished
    scroller.abortAnimation()
    if (scrubber.isOnHandle(e.x, e.y) && selection.size == 0) {
      mode = Mode.Scrub
      parent?.requestDisallowInterceptTouchEvent(true)
      scrubber.start(e.y)
    } else {
      mode = Mode.Press
      val stop = wasMoving || model.isZooming
      tapMayZoom = !stop
      pressedChip = if (stop) -1 else chipAt(e.x, e.y)
      val position = if (stop) -1 else model.layout().at(e.x, model.scroll + e.y, true)
      pressed(position)
      if (!stop && pressedChip < 0) pressedChip = chipAt(e.x, e.y)
      pressedHead = if (stop || position >= 0) -1 else headingAt(e.y)
      if (position >= 0 && selection.size == 0 && Levels.tapZooms(model.settled) == null) postDelayed(preload, PRELOAD_MS)
      val isSecondary = e.isFromSource(InputDevice.SOURCE_MOUSE) && e.buttonState and MotionEvent.BUTTON_SECONDARY != 0
      if (position >= 0 || pressedHead >= 0) if (isSecondary) longPress.run() else postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
    }
    postInvalidateOnAnimation()
  }

  private fun moved(e: MotionEvent) {
    val y = e.y + sheet.offset(e)
    when (mode) {
      Mode.Press -> if (abs(e.y - downY) > slop || abs(e.x - downX) > slop * 2) {
        pressed(-1)
        mode = Mode.Scroll
        // From the crossing on, so nothing jumps.
        parent?.requestDisallowInterceptTouchEvent(true)
      }
      Mode.Scroll -> if (model.isZooming) model.carry(y - lastScrollY) else drag(y - lastScrollY, e.x)
      Mode.Select -> selectTo(model.layout().at(e.x, model.scroll + e.y, false))
      Mode.Scrub -> scrubber.move(e.y)
      Mode.Pinch, Mode.None -> Unit
    }
    rememberPointer(e)
    if (mode == Mode.Select) push()
    postInvalidateOnAnimation()
  }

  private fun up(e: MotionEvent, velocity: VelocityTracker) {
    removeCallbacks(longPress)
    velocity.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
    val isUp = e.actionMasked == MotionEvent.ACTION_UP
    val position = pressedAt
    val heading = pressedHead
    val zoomsTo = Levels.tapZooms(model.settled)
    if (mode == Mode.Press && isUp && zoomsTo != null && tapMayZoom && selection.size == 0) {
      // Photos this small do not open, as on iOS and in the system's Photos: a tap zooms in where it lands.
      play(Haptic.Tick)
      zoomTo(zoomsTo, e.x, e.y)
    } else if (mode == Mode.Press && isUp) {
      if (position >= 0) tapped(position)
      else if (heading >= 0 && selection.size > 0) selectSection(heading)
    }
    val isSheets = sheet.end(if (mode == Mode.Scroll && isUp) -velocity.yVelocity else 0f)
    if (mode == Mode.Scroll && isUp && !isSheets) {
      if (model.isZooming) throwAfter = -velocity.yVelocity
      else if (abs(velocity.yVelocity) > config.scaledMinimumFlingVelocity) fling(-velocity.yVelocity)
    }
    if (mode == Mode.Select) selection.dragEnd()
    scrubber.end(clock())
    glowTop.onRelease()
    glowBottom.onRelease()
    pressed(-1)
    mode = Mode.None
    tracker?.recycle()
    tracker = null
    applyPending()
    postInvalidateOnAnimation()
  }

  private fun drag(dy: Float, x: Float) {
    var d = -dy.toDouble()
    val place = x / width
    if (d > 0 && EdgeEffectCompat.getDistance(glowTop) > 0f) d += EdgeEffectCompat.onPullDistance(glowTop, (-d / height).toFloat(), place) * height
    if (d < 0 && EdgeEffectCompat.getDistance(glowBottom) > 0f) d -= EdgeEffectCompat.onPullDistance(glowBottom, (d / height).toFloat(), 1 - place) * height
    d = sheet.before(d)
    val before = model.scroll
    moveTo(before + d, byUser = true)
    val over = sheet.after(d - (model.scroll - before))
    if (over < -.5) EdgeEffectCompat.onPullDistance(glowTop, (-over / height).toFloat(), place)
    if (over > .5) EdgeEffectCompat.onPullDistance(glowBottom, (over / height).toFloat(), 1 - place)
  }

  internal fun tapped(position: Int) {
    val snapshot = model.snapshot ?: return
    if (selection.size > 0 && isSelectable) {
      toggle(position)
    } else {
      performClick()
      listener.onOpen(position)
    }
    nodes.positionChanged(snapshot, position)
  }

  override fun performClick(): Boolean {
    super.performClick()
    return true
  }

  // ---- selecting

  internal fun isSelected(position: Int): Boolean = model.snapshot?.let { selection.contains(it, position) } == true

  internal fun toggle(position: Int) {
    val snapshot = model.snapshot ?: return
    if (!isSelectable) return
    val on = !isSelected(position)
    selection.set(snapshot, position, position + 1, on)
    play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
    selectionChanged()
  }

  /** All of them, or none when all of them were. */
  internal fun selectSpan(first: Int, until: Int) {
    val snapshot = model.snapshot ?: return
    if (!isSelectable || until <= first) return
    val on = !painter.isAllSelected(snapshot, first, until)
    selection.set(snapshot, first, until, on)
    play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
    selectionChanged()
  }

  internal fun selectSection(section: Int) = model.layout().let { selectSpan(it.starts[section], it.end(section)) }

  internal fun selectMark(mark: Int) = model.layout().let { selectSpan(it.marks[mark], it.markEnd(mark)) }

  private fun selectionChanged() {
    nodes.contentChanged()
    invalidate()
  }

  /** Something else changed the selection. */
  fun selectionMoved() {
    nodes.contentChanged()
    invalidate()
  }

  private fun selectTo(position: Int) {
    val snapshot = model.snapshot ?: return
    if (position < 0 || position == selectTo || selectFrom !in 0 until snapshot.size) return
    selectTo = position
    selection.dragTo(snapshot, selectFrom, position)
    play(Haptic.FastTick)
    selectionChanged()
  }

  private val longPress: Runnable = Runnable {
    if (mode != Mode.Press || !isSelectable) return@Runnable
    when {
      pressedChip in model.layout().marks.indices -> {
        // A label selects its month, as a heading does.
        play(Haptic.LongPress)
        selectMark(pressedChip)
        mode = Mode.None
        pressed(-1)
      }
      pressedAt >= 0 -> {
        mode = Mode.Select
        parent?.requestDisallowInterceptTouchEvent(true)
        selectFrom = pressedAt
        selectTo = -1
        selection.dragStart()
        play(Haptic.LongPress)
        selectTo(pressedAt)
        pressed(-1)
        push()
      }
      pressedHead >= 0 -> {
        play(Haptic.LongPress)
        selectSection(pressedHead)
        mode = Mode.None
        pressed(-1)
      }
    }
  }

  /** A drag near the top or bottom scrolls on, faster towards the edge. */
  private val autoScroll: Runnable = object : Runnable {
    override fun run() {
      val push = if (mode == Mode.Select) pushAt(lastY) else 0f
      isPushing = push != 0f
      if (push == 0f) return
      if (!model.isZooming) {
        moveTo(model.scroll + push * 26 * dp, byUser = false)
        selectTo(model.layout().at(lastX, model.scroll + lastY, false))
      }
      postOnAnimation(this)
    }
  }
  private var isPushing = false

  private fun pushAt(y: Float): Float {
    val edge = 110 * dp
    return when {
      y < edge -> -(edge - y) / edge
      y > height - edge -> (y - (height - edge)) / edge
      else -> 0f
    }
  }

  private fun push() {
    if (isPushing || pushAt(lastY) == 0f) return
    isPushing = true
    postOnAnimation(autoScroll)
  }

  /** The section whose heading is at [y] of the view, or -1. */
  internal fun headingAt(y: Float): Int {
    val layout = model.layout()
    if (model.isZooming || !model.hasPhotos || layout.arrangement != Arrangement.Headings) return -1
    val at = model.scroll + y
    if (at < layout.tops[0]) return -1
    val section = layout.sectionAt(at)
    return if (at - layout.tops[section] in layout.header * .25..layout.header.toDouble()) section else -1
  }

  private fun chipAt(x: Float, y: Float): Int {
    val snapshot = model.snapshot ?: return -1
    val layout = model.layout()
    if (!layout.isFlow || layout.period == Period.Day) return -1
    val high = painter.chipHeight / 2 + 4 * dp
    val chips = painter.chips(layout, snapshot)
    for (k in painter.firstShownChip(layout, chips) until chips.size) {
      // Where it is drawn, and only while it is.
      val middle = painter.chipMiddle(layout, chips, k)
      if (middle > height + high) break
      if (painter.chipAlpha(layout, chips, k) > .5f && y in middle - high..middle + high && x in painter.chipLeft(chips[k]) - 4 * dp..painter.chipLeft(chips[k]) + chips[k].width + 4 * dp) return chips[k].mark
    }
    return -1
  }

  // ---- keys and mice

  override fun onGenericMotionEvent(event: MotionEvent): Boolean {
    if (event.action != MotionEvent.ACTION_SCROLL || !model.hasPhotos) return super.onGenericMotionEvent(event)
    val by = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
    if (by == 0f) return super.onGenericMotionEvent(event)
    if (event.metaState and KeyEvent.META_CTRL_ON != 0) {
      if (!model.isZooming) zoomTo(model.settled + if (by > 0) -1 else 1, event.x, event.y)
    } else {
      scroller.abortAnimation()
      moveTo(model.scroll - by * config.scaledVerticalScrollFactor, byUser = true)
    }
    return true
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
    if (!model.hasPhotos) return super.onKeyDown(keyCode, event)
    val ctrl = event.isCtrlPressed || event.isMetaPressed
    val handled = when (keyCode) {
      KeyEvent.KEYCODE_DPAD_LEFT -> moveCursor(if (isRtl) 1 else -1, 0, event.isShiftPressed)
      KeyEvent.KEYCODE_DPAD_RIGHT -> moveCursor(if (isRtl) -1 else 1, 0, event.isShiftPressed)
      KeyEvent.KEYCODE_DPAD_UP -> moveCursor(0, -1, event.isShiftPressed)
      KeyEvent.KEYCODE_DPAD_DOWN -> moveCursor(0, 1, event.isShiftPressed)
      KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> atCursor { tapped(it) }
      KeyEvent.KEYCODE_SPACE -> atCursor { toggle(it) }
      KeyEvent.KEYCODE_PAGE_DOWN -> scrollPage(1)
      KeyEvent.KEYCODE_PAGE_UP -> scrollPage(-1)
      KeyEvent.KEYCODE_MOVE_HOME -> true.also { scrollToTop() }
      KeyEvent.KEYCODE_MOVE_END -> true.also { moveTo(model.maxScroll(), byUser = true) }
      KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> ctrl.also { if (it) zoomIn() }
      KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> ctrl.also { if (it) zoomOut() }
      else -> false
    }
    return handled || super.onKeyDown(keyCode, event)
  }

  private inline fun atCursor(act: (Int) -> Unit): Boolean {
    val position = painter.cursor
    if (position !in 0 until model.size) return false
    act(position)
    return true
  }

  private var cursorAnchor = -1

  private fun moveCursor(dx: Int, dy: Int, extend: Boolean): Boolean {
    val layout = model.layout()
    val from = painter.cursor
    // One photo a row: up and down are the photos before and after, however tall each is.
    val to = if (from !in 0 until model.size) model.topPosition() else if (dx != 0 || layout.isShaped) (from + dx + dy).coerceIn(0, model.size - 1) else {
      val y = layout.top(from)
      val x = layout.left(from) + layout.cell / 2
      if (dy < 0) (if (y <= layout.first + layout.header) from else layout.at(x, y - layout.pitch / 2 - if (layout.slot(from) < layout.cols + layout.lead) layout.header else 0f, false))
      else layout.at(x, y + layout.pitch * 1.5 + if (layout.end(layout.sectionOf(from)) - 1 - from < layout.cols) layout.header else 0f, false)
    }
    // At the end of the list the focus goes on to what is beside the grid.
    if (to == from) return false
    if (extend && isSelectable && from >= 0) {
      if (cursorAnchor < 0) {
        cursorAnchor = from
        selection.dragStart()
      }
      selection.dragTo(model.snapshot!!, cursorAnchor, to)
      selectionChanged()
    } else if (cursorAnchor >= 0) {
      cursorAnchor = -1
      selection.dragEnd()
    }
    painter.cursor = to
    if (model.nudge(to)) scrolledBySelf()
    nodes.focus(to)
    invalidate()
    return true
  }

  override fun onFocusChanged(gainFocus: Boolean, direction: Int, previous: Rect?) {
    super.onFocusChanged(gainFocus, direction, previous)
    if (!gainFocus) painter.cursor = -1 else if (!isInTouchMode && painter.cursor < 0 && model.hasPhotos) painter.cursor = model.topPosition()
    invalidate()
  }

  override fun dispatchHoverEvent(event: MotionEvent): Boolean = nodes.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

  // ---- accessibility, see GridNodes

  internal fun scrollBy(direction: Int): Boolean = scrollPage(direction)

  internal fun scrubStep(direction: Int) {
    scrubber.step(direction, clock())
    postInvalidateOnAnimation()
  }

  override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> scrollPage(1)
    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> scrollPage(-1)
    else -> super.performAccessibilityAction(action, arguments)
  }

  private companion object {
    const val REST_MS = 250L

    /** After a zoom the list stays as it is for this long. */
    const val CALM_MS = 300L
    const val REST_AGAIN_MS = 200L
    const val REST_TRIES = 60
    const val PRELOAD_MS = 40L

    /** Nearly at the top is at the top (iOS `RollingTitle`, 24 points): waiting for the very top, the mark came as the scroll all but stopped. */
    const val AT_TOP_DP = 24f
  }
}
