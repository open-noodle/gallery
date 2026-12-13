package de.opennoodle.gallery.ui.timeline

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.FrameSpring
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A level at a scale and a place, as one frame shows it. The first drawn is at the bottom. */
class DrawnGrid {
  lateinit var layout: GridLayout
  var level = 0
  var scale = 1f
  var originX = 0f
  var originY = 0.0
  var alpha = 1f

  /** It hides what is under it as far as [alpha] says, gaps included. */
  var covers = false

  /** It is what the grid shows, and not something that fades out over it. */
  var isMain = true

  /** Down the screen, where it is stretched: three a row on its way to one photo a row at each photo's shape. */
  var scaleY = 1f

  /** The pinched photo, drawn whole however far the others have faded ([around]); -1 when there is none. */
  var anchor = -1
  var around = 1f

  /** Photos are shown whole, at their own shape, and not as the middle square. */
  var whole = false

  fun set(
    layout: GridLayout, level: Int, scale: Float, x: Float, y: Double, alpha: Float, covers: Boolean, isMain: Boolean, scaleY: Float = scale,
    anchor: Int = -1, around: Float = 1f,
  ) {
    this.layout = layout
    this.level = level
    this.scale = scale
    originX = x
    originY = y
    this.alpha = alpha
    this.covers = covers
    this.isMain = isMain
    this.scaleY = scaleY
    this.anchor = anchor
    this.around = around
    whole = layout.isShaped || anchor >= 0
  }
}

/**
 * Where every photo is: the levels, the scroll position, and the zoom between levels. It draws nothing and knows no clock; the
 * view tells it about fingers and frames.
 *
 * Zooming, as on iOS. Down the screen, the point of a photo that was under two fingers stays under
 * them, in every level and at every size. Across, every level has an odd number of columns, so a nearer level is a block of
 * the one the pinch started in: the left, middle or right three of five, as the fingers are on the left, the middle or the
 * right, and the other way round zooming out. The pinched photo's center goes from its column in one level to its column in
 * the next as the fingers go, so at every whole level both edges of the grid meet the screen's and nothing moves when they
 * lift. Fingers that wander sideways take the grid along; let go, it keeps the whole cells of that. Past the nearest level the
 * fingers zoom on into the photo, up to [BEYOND_MOST] times, and let go it springs back. A flow is made to start part-way along
 * its first row, so that the photo under the fingers has the same neighbors in the same cells in every level: its row never
 * changes, and the other rows change in place.
 *
 * Where the list knows each photo's shape, one a row shows each photo whole at its shape ([GridLayout.isShaped]). Between three
 * a row and that, the three-a-row grid alone grows and every row stretches by the same amount, the side columns as much as the
 * middle, until the pinched photo stands at its shape; only in the last [HAND_OVER] of the way does one a row lie under it,
 * the others giving way to it (iOS `MorphLayer`).
 */
class GridModel(
  private val reduced: () -> Boolean = { false },
  /** Whether a level has something better than colors to show at this place. */
  private val isReady: (DrawnGrid) -> Boolean = { true },
  /** The nearest level changed, under the fingers or on the way. */
  private val onLevel: (Int) -> Unit = {},
) {
  var snapshot: IndexSnapshot? = null
    private set
  var metrics = GridMetrics(0, 0, 1f)
    private set
  var style = GridStyle()
    private set

  val size: Int get() = snapshot?.size ?: 0
  val isLaidOut: Boolean get() = metrics.width > 0 && metrics.height > 0
  val hasPhotos: Boolean get() = isLaidOut && size > 0

  /** The level at rest, or the one a zoom started from. */
  var settled = Levels.START
    private set

  /** Between levels while zooming. */
  var zoom = settled.toFloat()
    private set
  var isZooming = false
    private set
  var scroll = 0.0
    private set

  private val layouts = arrayOfNulls<GridLayout>(Levels.count)
  private val starts = arrayOfNulls<IntArray>(Period.entries.size)

  // ---- layouts

  fun layout(level: Int = settled): GridLayout = layouts[level] ?: make(level).also { layouts[level] = it }

  private fun make(level: Int): GridLayout {
    val arrangement = arrangement(level)
    val period = period(level)
    val header = when (arrangement) {
      Arrangement.Flow -> 0f
      Arrangement.Gaps -> Levels.YEAR_GAP_DP * metrics.dp
      Arrangement.Headings -> Levels.headingHeight(level, period, metrics.dp) * metrics.textScale
    }
    return GridLayout(
      size, metrics.width, Levels.columns(level, metrics.width, metrics.dp), Levels.gap(level, metrics.dp), period, arrangement, header,
      metrics.topInset + metrics.head, metrics.bottomInset + metrics.foot, metrics.rtl, periods(period), shapes = snapshot?.shapes,
    )
  }

  fun arrangement(level: Int): Arrangement = when {
    // Ranked: no dates at all.
    snapshot?.order == TimelineOrder.Ranked -> Arrangement.Flow
    // As on iOS (`Density.flows`, `gaps`): without day headings every level is one filled grid, with months and then years as
    // chips down the edge; with them, the two furthest show years, as a flow with chips and then as blocks with a gap between them.
    level == Levels.last && style.dayHeadings -> Arrangement.Gaps
    style.dayHeadings && level < Levels.PAGED -> Arrangement.Headings
    else -> Arrangement.Flow
  }

  fun period(level: Int): Period =
    if (style.dayHeadings && style.sparse && level < Levels.PAGED) Period.Month else Levels.period(level)

  private fun periods(period: Period): IntArray =
    starts[period.ordinal] ?: (snapshot?.takeIf { it.order != TimelineOrder.Ranked }?.let { periodStarts(it, period) } ?: IntArray(0)).also { starts[period.ordinal] = it }

  fun maxScroll(level: Int = settled): Double = max(0.0, layout(level).height - metrics.height)

  /** The first row of photos can be seen. */
  fun topShows(layout: GridLayout = layout()): Boolean = scroll + metrics.readFrom < layout.first + layout.pitch

  /** Where the part above the photos ends, in the view. While zooming, see [edge]. */
  val headEnd: Float get() = (metrics.topInset + metrics.head - scroll).toFloat()

  /** Where the part above the photos ends in the frame that was last made. */
  var edge = 0f
    private set

  /** The photo read first. */
  fun topPosition(): Int =
    if (isJumped) jumpedTo
    else layout().at(if (metrics.rtl) metrics.width - 1f else 0f, scroll + metrics.topInset + 100 * metrics.dp, false)

  /**
   * A photo of the month the list is in. A month that starts part-way along a row has that row and the rows below, as a step of
   * the scrubber has it ([ScrubTrack.month]): so of the row read first, the last photo, unless a jump put a photo there.
   */
  fun monthPosition(): Int {
    val top = topPosition()
    if (isJumped) return top
    val layout = layout()
    return layout.at(if (metrics.rtl) 0f else metrics.width - 1f, layout.top(top) + 1, false)
  }

  /** The last photo on screen above the bar. */
  fun bottomPosition(): Int = max(
    topPosition(),
    layout().at(if (metrics.rtl) 0f else metrics.width - 1f, scroll + metrics.height - metrics.bottomInset - min(metrics.foot, 110 * metrics.dp), false),
  )

  // ---- what is shown

  /** Another list, or the first. [anchor] is where it was when it was last shown. */
  fun show(next: IndexSnapshot?, anchor: TimelineAnchor? = null) {
    stopZoom()
    forgetLayouts()
    snapshot = next
    starts.fill(null)
    scroll = 0.0
    jumpedTo = -1
    if (anchor != null && hasPhotos) restore(anchor, next!!)
  }

  private fun restore(anchor: TimelineAnchor, at: IndexSnapshot) {
    val position = at.positionOf(anchor)
    if (position >= 0 && anchor.offset == UNDER_HEADER) return jumpTo(position)
    if (position >= 0) scroll = (layout().top(position) - anchor.offset).coerceIn(0.0, maxScroll())
  }

  /** Only what tiles show changed, so every photo stays where it is. */
  fun retile(next: IndexSnapshot) {
    snapshot = next
  }

  /**
   * The same list with photos added or removed. What is on screen stays: the photo below the header keeps its place, and in a
   * flow its column too. At the very top new photos come in from the top.
   */
  fun swap(next: IndexSnapshot) {
    val before = snapshot
    if (before == null || !hasPhotos || next.size == 0) return show(next)
    if (isZooming) finishZoom(nearest())
    val old = layout()
    val anchor = anchorOf(before, old)
    val wasTop = topShows(old)
    val column = if (anchor != null) old.visual(positionBelowHeader(old)) else 0
    snapshot = next
    starts.fill(null)
    forgetLayouts()
    jumpedTo = -1
    if (anchor == null) {
      scroll = 0.0
      return
    }
    val position = next.positionOf(anchor, before)
    if (old.isFlow && !wasTop) layouts[settled] = layout().let { it.shifted(it.leadFor(position, column)) }
    scroll = (layout().top(position) - anchor.offset - fraction(old, anchor, before)).coerceIn(0.0, maxScroll())
  }

  // An anchor has whole pixels. What is left of one would make the grid tremble with every swap.
  private fun fraction(old: GridLayout, anchor: TimelineAnchor, before: IndexSnapshot): Double {
    val position = before.positionOf(anchor.row)
    return if (position < 0) 0.0 else old.top(position) - scroll - anchor.offset
  }

  private fun positionBelowHeader(layout: GridLayout) = layout.at(if (metrics.rtl) metrics.width - 1f else 0f, scroll + metrics.readFrom, false)

  private fun anchorOf(of: IndexSnapshot, layout: GridLayout): TimelineAnchor? {
    if (scroll <= 1.0) return null
    val position = positionBelowHeader(layout)
    return of.anchorAt(position, floor(layout.top(position) - scroll).toInt())
  }

  /** What to keep to come back here. Null at the top. */
  fun anchor(): TimelineAnchor? = if (hasPhotos) anchorOf(snapshot!!, layout()) else null

  fun resize(next: GridMetrics) {
    if (next == metrics) return
    val old = layouts[settled]?.takeIf { hasPhotos }
    // Of the same size: something above or below changed. Else the photo a third of the way down stays there.
    val sameSize = next.width == metrics.width && next.height == metrics.height
    val line = if (sameSize) metrics.readFrom.toDouble() else metrics.height / 3.0
    val keep = old?.takeIf { scroll > 30 * metrics.dp }?.at(if (metrics.rtl) metrics.width - 1f else 0f, scroll + line, false) ?: -1
    val keepY = if (keep >= 0) old!!.top(keep) - scroll else 0.0
    if (isZooming) finishZoom(nearest())
    stopZoom()
    forgetLayouts()
    val height = metrics.height
    metrics = next
    jumpedTo = -1
    if (keep >= 0 && hasPhotos) {
      val y = if (sameSize) keepY else next.height / 3.0 * (keepY / (height / 3.0)).coerceIn(0.0, 1.0)
      scroll = (layout().top(keep) - y).coerceIn(0.0, maxScroll())
    } else if (old != null) {
      scroll = 0.0
    }
  }

  fun restyle(next: GridStyle) {
    if (next == style) return
    val keep = if (hasPhotos && scroll > 30 * metrics.dp) positionBelowHeader(layout()) else -1
    val keepY = if (keep >= 0) layout().top(keep) - scroll else 0.0
    if (isZooming) finishZoom(nearest())
    stopZoom()
    style = next
    forgetLayouts()
    if (keep >= 0) scroll = (layout().top(keep) - keepY).coerceIn(0.0, maxScroll())
  }

  /**
   * Where a list opens that was asked for at [settled]: one that fits on a screen at the densest level with days opens there, not at
   * a level of month or year chips, which would cover its few photos.
   */
  fun openingLevel(): Int = if (settled >= Levels.PAGED && hasPhotos && maxScroll(Levels.START) <= 0.0) Levels.START else settled

  /** The level without any movement, as when the grid is shown for the first time. */
  fun snapTo(level: Int) {
    val position = if (hasPhotos && scroll > 1.0) positionBelowHeader(layout()) else -1
    val y = if (position >= 0) layout().top(position) - scroll else 0.0
    stopZoom()
    settled = level
    zoom = level.toFloat()
    ticked = level
    jumpedTo = -1
    if (hasPhotos) scroll = if (position >= 0) (layout().top(position) - y).coerceIn(0.0, maxScroll()) else 0.0
  }

  private fun forgetLayouts() {
    layouts.fill(null)
    leaving.clear()
  }

  // ---- scrolling

  private var jumpedTo = -1
  private var jumpedAt = 0.0
  private val isJumped: Boolean get() = jumpedTo in 0 until size && scroll == jumpedAt

  /** How far it moved. */
  fun scrollTo(y: Double): Double {
    if (!hasPhotos || isZooming) return 0.0
    val before = scroll
    scroll = y.coerceIn(0.0, maxScroll())
    return scroll - before
  }

  /** Puts [anchor]'s photo back where it stood, its offset kept; under the header when it has none. False: it is not in the list. */
  fun stand(anchor: TimelineAnchor): Boolean {
    val at = snapshot?.takeIf { hasPhotos } ?: return false
    val position = at.positionOf(anchor)
    if (position < 0) return false
    if (anchor.offset == UNDER_HEADER) {
      jumpTo(position)
      return true
    }
    if (isZooming) finishZoom(nearest())
    leaving.clear()
    layouts[settled] = layout().shifted(0)
    scroll = (layout().top(position) - anchor.offset).coerceIn(0.0, maxScroll())
    return true
  }

  /** Puts a photo, with its heading when it is the first below it, just under the header. */
  fun jumpTo(position: Int) {
    if (!hasPhotos || position !in 0 until size) return
    if (isZooming) finishZoom(nearest())
    leaving.clear()
    layouts[settled] = layout().shifted(0)
    val layout = layout()
    val section = layout.sectionOf(position)
    val y = if (layout.starts[section] == position) layout.tops[section] else layout.top(position)
    scroll = if (position == 0) 0.0 else (y - metrics.topInset - 92 * metrics.dp).coerceIn(0.0, maxScroll())
    jumpedTo = position
    jumpedAt = scroll
  }

  /** Scrolls a photo that cannot be seen to [share] of the way down. True when it moved. */
  fun reveal(position: Int, share: Float = .4f, always: Boolean = false): Boolean {
    if (!hasPhotos || position !in 0 until size) return false
    if (isZooming) finishZoom(nearest())
    val layout = layout()
    val y = layout.top(position) - scroll
    val bottom = metrics.height - metrics.bottomInset - min(metrics.foot, 110 * metrics.dp)
    if (!always && y >= metrics.readFrom && y + layout.cellHeight(position) <= bottom) return false
    leaving.clear()
    val before = scroll
    scroll = (layout.top(position) - metrics.height * share).coerceIn(0.0, maxScroll())
    return scroll != before
  }

  /** Scrolls only as far as it has to for a photo to be between header and bar. */
  fun nudge(position: Int): Boolean {
    if (!hasPhotos || position !in 0 until size || isZooming) return false
    val layout = layout()
    val top = layout.top(position) - scroll
    val bottom = metrics.height - metrics.bottomInset - min(metrics.foot, 110 * metrics.dp)
    val by = if (top < metrics.readFrom + 8 * metrics.dp) top - metrics.readFrom - 8 * metrics.dp
    else if (top + layout.cellHeight(position) > bottom) top + layout.cellHeight(position) - bottom else 0.0
    return by != 0.0 && scrollTo(scroll + by) != 0.0
  }

  /** Near the top nobody sees a flow start in the corner again. */
  fun closeUp() {
    val layout = layout()
    val top = positionBelowHeader(layout)
    val y = layout.top(top) - scroll
    layouts[settled] = layout.shifted(0)
    if (scroll > 1.0) scroll = (layout().top(top) - y).coerceIn(0.0, maxScroll())
  }

  /** The first row is seen and does not start in the corner: it does, in a fade. Only when nothing moves. */
  fun straighten(): Boolean {
    val layout = layout()
    if (isZooming || layout.lead == 0 || !topShows(layout)) return false
    leaving += Leaving(settled, layout, 1f).also { it.rest(0f, -scroll, 1f, scroll) }
    layouts[settled] = layout.shifted(0)
    scroll = scroll.coerceIn(0.0, maxScroll())
    return true
  }

  val isFading: Boolean get() = leaving.isNotEmpty()

  // ---- zooming

  private var anchor = 0
  private var anchorV = 0f

  /** Where the fingers are down the screen, plus [offset]. */
  private var fingerY = 0f

  /** How far the fingers went sideways since the pinch began, which takes the grid along. */
  private var panX = 0f
  private var fingerX0 = 0f

  /** The column the pinched photo goes to in each level, counted from the left: the block under the fingers. */
  private val columns = IntArray(Levels.count)

  /** The held place in each level's own coordinates: across the center of [columns], down the point under the fingers. */
  private val holdX = FloatArray(Levels.count)
  private val holdY = DoubleArray(Levels.count)
  private var holdsTop = false

  /** From the fingers to the edge they hold, when they are above the photos, or to the point they held when caught. */
  private var offset = 0f

  /** Past the nearest level: everything this much larger, around the point the fingers were at as they went past it. */
  private var beyond = 1f
  private var beyondX = 0f
  private var beyondY = 0f
  private var target = Levels.START
  private var ticked = Levels.START
  private val springZoom = FrameSpring(Spring.Density)
  private val springX = FrameSpring(Spring.Density)
  private val springY = FrameSpring(Spring.Density)
  private var isSettling = false
  private var beside = -1
  private var sideways = 0

  private var span = 0f
  private var pitchAtSpan = 0f

  // Where the fingers were lately: time, zoom, x, y.
  private val past = FloatArray(4 * PAST)
  private var pastCount = 0

  private val middleY: Float get() = metrics.height * .45f

  /**
   * Where the pinched photo's center stands across the screen: from its column in one level to its column in the next, as far
   * as the zoom has gone between them (iOS `Pinch.center`), and as far as the fingers went sideways.
   */
  private val heldX: Float get() {
    val a = floor(zoom).toInt().coerceIn(0, Levels.last - 1)
    val f = (zoom - a).coerceIn(0f, 1f)
    return holdX[a] + (holdX[a + 1] - holdX[a]) * f + panX
  }

  private fun beyondX(x: Float) = beyondX + (x - beyondX) * beyond

  /**
   * [y] past the nearest level, for a grid whose held point is [hold] down its own content. That point is placed and the rest
   * hangs from it at the scale the grid is drawn at: a list of one photo a row is tens of millions of pixels long, and the last
   * digit of a float scale there is a pixel or more.
   */
  private fun beyondY(layout: GridLayout, scale: Float, y: Double, hold: Double): Double {
    if (beyond == 1f) return y
    val drawn = scale * beyond
    val at = y + hold * scale
    return pinned(layout, drawn, beyondY + (at - beyondY) * beyond - hold * drawn)
  }

  /** Where a level drawn [scale] times its size starts, past the nearest level too: drawn, it is [beyond] times larger still. */
  private fun originX(level: Int, scale: Float) = beyondX(heldX - holdX[level] * scale)

  private fun originY(level: Int, scale: Float) =
    layout(level).let { beyondY(it, scale, pinned(it, scale, fingerY - holdY[level] * scale), holdY[level]) }

  /** Neither end of the list comes away from its place on the screen, so nothing has to come back afterwards. */
  private fun pinned(layout: GridLayout, scale: Float, y: Double): Double {
    val top = layout.first * (1 - scale)
    val end = metrics.height - layout.bottomPad - (layout.height - layout.bottomPad) * scale
    return y.coerceIn(min(end, top), top)
  }

  private fun pitchAt(zoom: Float): Float {
    val a = floor(zoom).toInt().coerceIn(0, Levels.last - 1)
    val from = ln(layout(a).pitch)
    return exp(from + (ln(layout(a + 1).pitch) - from) * (zoom - a))
  }

  /** The zoom at which photos have this size, none nearer than the nearest level. A little past the last it gives, and then no more. */
  private fun zoomFor(pitch: Float): Float {
    val p = ln(pitch)
    for (a in 0 until Levels.last) {
      val from = ln(layout(a).pitch)
      val to = ln(layout(a + 1).pitch)
      val z = a + if (from == to) 0f else (from - p) / (from - to)
      if (a == 0 && z < 0f) return 0f
      if (z <= a + 1f) return z
      if (a == Levels.last - 1) return Levels.last + GIVE * (1 - exp((Levels.last - z) * 1.6f))
    }
    return Levels.last.toFloat()
  }

  fun nearest(): Int = zoom.roundToInt().coerceIn(0, Levels.last)

  private fun tick() {
    val level = nearest()
    if (level != ticked) {
      ticked = level
      onLevel(level)
    }
  }

  /** Two fingers are down and have not moved: the levels on either side may be made ready, where they would be seen. */
  fun prepareZoom(x: Float, y: Float) {
    if (hasPhotos && !isZooming) hang(x, y)
  }

  fun pinchBegin(x: Float, y: Float, span: Float) {
    if (!hasPhotos) return
    beginZoom(x, y)
    this.span = max(1f, span)
    pitchAtSpan = pitchAt(zoom) * beyond
    pastCount = 0
  }

  fun pinchTrack(x: Float, y: Float, span: Float, time: Long) {
    if (!isZooming) return
    panX = x - fingerX0
    fingerY = y + offset
    val nearest = layout(0).pitch
    var want = pitchAtSpan * span / this.span
    if (want > nearest * BEYOND_MOST) {
      // No further, and coming back it shrinks at once.
      this.span = max(1f, span)
      pitchAtSpan = nearest * BEYOND_MOST
      want = pitchAtSpan
    }
    if (want > nearest) {
      if (beyond == 1f) {
        beyondX = x
        beyondY = y
      }
      beyond = want / nearest
      zoom = 0f
    } else {
      beyond = 1f
      zoom = zoomFor(want)
    }
    val k = (pastCount++ % PAST) * 4
    past[k] = (time % TIMES).toFloat()
    past[k + 1] = zoom
    past[k + 2] = panX
    past[k + 3] = fingerY
    tick()
  }

  /**
   * Settles at most one level away, by where it is and how fast it goes. Past the nearest level the fingers' speed is the photo's,
   * not the levels': it is dropped, so nothing swings and scrolling is back at once.
   */
  fun pinchEnd(time: Long, cancelled: Boolean) {
    if (!isZooming || isSettling) return
    val now = (time % TIMES).toFloat()
    val still = cancelled || beyond > 1f
    val v = if (still) 0f else speed(now, 1).coerceIn(-12f, 12f)
    val to = (zoom + v * .12f).roundToInt().coerceIn(floor(zoom).toInt(), ceil(zoom).toInt()).coerceIn(0, Levels.last)
    settle(to, v, if (still) 0f else speed(now, 2), if (still) 0f else speed(now, 3))
  }

  /** The same without fingers, around [y]. */
  fun zoomTo(level: Int, x: Float = metrics.width / 2f, y: Float = middleY) {
    if (!hasPhotos || level !in 0..Levels.last || (level == settled && !isZooming)) return
    beginZoom(x, y)
    settle(level, 0f)
  }

  /** Speed over the last moments. Fingers that stood still before they lifted have none. */
  private fun speed(now: Float, part: Int): Float {
    if (pastCount < 2) return 0f
    val z = ((pastCount - 1) % PAST) * 4
    if (now - past[z] !in 0f..50f) return 0f
    var a = z
    for (n in 2..min(PAST, pastCount)) {
      val k = ((pastCount - n) % PAST) * 4
      if (past[z] - past[k] > 90f) break
      a = k
    }
    val dt = past[z] - past[a]
    return if (dt < 4f) 0f else (past[z + part] - past[a + part]) / dt * 1000f
  }

  // One level becomes the next: following the fingers, but never faster than a fade, and not before the next one has its
  // pictures. [pair] is the level on top, over its own background, and [blend] how far it has gone.
  private var pair = -1
  private var blend = 0f
  private var waited = 0f

  /** A level that was on its way out when it stopped being one of the two. It goes on fading, on top of them. */
  private class Leaving(val level: Int, val layout: GridLayout, var value: Float) {
    var holdX = 0f
    var holdY = 0.0
    var x = 0f
      private set
    private var y = 0.0
    var scale = 1f
      private set
    private var at = 0.0
    var waited = 0f

    /** Nothing is held: it is where it is, and scrolls with the list. */
    fun rest(x: Float, y: Double, scale: Float, scroll: Double) {
      this.x = x
      this.y = y
      this.scale = scale
      at = scroll
    }

    /** Two fingers have it again: [x] is where the pinched photo's center is, [y] the fingers. */
    fun hold(x: Float, y: Float, scroll: Double) {
      holdX = (x - this.x) / scale
      holdY = (y - this.y - at + scroll) / scale
    }

    fun y(scroll: Double) = y + at - scroll

    fun moved(scroll: Double) = abs(scroll - at) > 2
  }

  private val leaving = ArrayList<Leaving>()

  private fun leave(level: Int, value: Float) {
    if (value < .02f) return
    // Never more than three grids on top of each other: each is the whole screen once more for the GPU.
    leaving.removeAll { it.level == level }
    if (leaving.isNotEmpty()) leaving.remove(leaving.minBy { it.value })
    leaving += Leaving(level, layout(level), value).also {
      it.holdX = holdX[level]
      it.holdY = holdY[level]
    }
  }

  private fun enter(a: Int) {
    val p = pair
    when (a) {
      p + 1 -> leave(p, 1 - blend)
      p - 1 -> leave(p + 1, blend)
      else -> if (blend < .5f) leave(p, 1f) else leave(p + 1, 1f)
    }
    blend = if (a > p) 0f else 1f
    // Come back before it had gone: it carries on from there.
    for (one in leaving.toList()) if (one.layout === layouts[one.level] && (one.level == a || one.level == a + 1)) {
      if (one.level == a && blend == 1f) blend = 1 - one.value else if (one.level == a + 1 && blend == 0f) blend = one.value else continue
      leaving -= one
    }
    pair = a
    waited = 0f
  }

  private val fade: Float get() = (if (reduced()) Duration.Quick else Duration.Base).millis / 1000f

  /** One frame of the swap between level [a] and the next. */
  private fun blend(a: Int, fraction: Float, seconds: Float) {
    if (pair < 0) {
      // It starts from what is shown, however far the fingers are already.
      pair = min(settled, Levels.last - 1)
      blend = (settled - pair).toFloat()
      waited = 0f
    }
    if (pair != a) enter(a)
    val want = ((fraction - SWAP_FROM) / SWAP_OVER).coerceIn(0f, 1f)
    if (blend == want) {
      waited = 0f
      return
    }
    if ((blend > .02f && blend < .98f) || waited >= WAIT || isReady(probe(if (want > blend) min(Levels.last, a + 1) else a))) {
      val d = seconds / fade
      blend = if (want > blend) min(want, blend + d) else max(want, blend - d)
    } else {
      waited += seconds
    }
    moves = true
  }

  private val asked = DrawnGrid()

  /** A level where it would be seen now. */
  private fun probe(level: Int): DrawnGrid {
    val layout = layout(level)
    val scale = if (isZooming) pitchAt(zoom) / layout.pitch else 1f
    asked.set(layout, level, if (isZooming) scale * beyond else 1f, if (isZooming) originX(level, scale) else 0f, if (isZooming) originY(level, scale) else -scroll, 1f, covers = false, isMain = true)
    return asked
  }

  /** Hangs every level on the photo under a point of the settled one. */
  private fun hang(x: Float, y: Float) {
    // Fingers above the first photo hold the edge where the photos start: what is above stays where it is.
    holdsTop = y < headEnd
    offset = if (holdsTop) headEnd - y else 0f
    val g = layout()
    anchor = g.at(x, scroll + y, false)
    anchorV = share(g, (scroll + y - g.top(anchor)).toFloat(), g.cellHeight(anchor))
    fingerX0 = x
    panX = 0f
    beyond = 1f
    fingerY = y + offset
    holdY[settled] = scroll + fingerY
    // Where across the grid the fingers are, 0 to 1: which block of its columns each other level is (iOS `Pinch.align`).
    val v = g.visual(anchor)
    val across = (x / (g.cols * g.pitch)).coerceIn(0f, 1f)
    for (l in 0..Levels.last) {
      val other = layout(l)
      val start = (across * abs(g.cols - other.cols)).roundToInt()
      columns[l] = if (l == settled) v else (if (other.cols <= g.cols) v - start else v + start).coerceIn(0, other.cols - 1)
    }
    holdX[settled] = v * g.pitch + g.cell / 2
    for (l in 0..Levels.last) if (l != settled) aim(l)
    for (one in leaving) one.hold(heldX, fingerY, scroll)
  }

  /**
   * A place in a cell [cell] tall, 0 to 1, or in the gap after it, 1 to 2, or further, in whole pitches: the same place in every
   * level, also where the photo is as tall as its shape makes it.
   */
  private fun share(layout: GridLayout, at: Float, cell: Float) = when {
    at <= cell -> at / cell
    at <= cell + layout.gap -> 1 + (at - cell) / layout.gap
    else -> 2 + (at - cell - layout.gap) / layout.pitch
  }

  private fun place(layout: GridLayout, share: Float, cell: Float) = when {
    share <= 1f -> share * cell
    share <= 2f -> cell + (share - 1) * layout.gap
    else -> cell + layout.gap + (share - 2) * layout.pitch
  }

  /**
   * Where a level is held: the center of the pinched photo's column in its block. A flow gets the empty cells that put the photo
   * in that column, unless its first row could be seen. Where the photo cannot be in that column, its row is held, and the cells
   * of the two grids still lie on each other.
   */
  private fun aim(level: Int) {
    var layout = layout(level)
    val column = columns[level]
    holdX[level] = column * layout.pitch + layout.cell / 2
    if (layout.isFlow) {
      // With the top of the list on screen, a first row that starts part-way would be seen: when the pinch starts, or when this
      // level brings it there, its rows being smaller (the grid straightened it once the fingers lifted, everything moving).
      val lead = if (holdsTop || topShows(layout(settled))) 0 else layout.leadFor(anchor, column)
      // A level is drawn as small as the next one out before it gives way to it.
      val least = if (level < Levels.last) min(1f, layout(level + 1).pitch / layout.pitch) else 1f
      layout = layout.shifted(if (lead != 0 && showsTop(layout.shifted(lead), least)) 0 else lead)
      layouts[level] = layout
    }
    holdY[level] = if (holdsTop) layout.first else layout.top(anchor) + place(layout, anchorV, layout.cellHeight(anchor))
  }

  /** Whether any of the first row of [layout] comes on screen with the pinched photo held under the fingers, drawn down to [least] of its size. */
  private fun showsTop(layout: GridLayout, least: Float): Boolean {
    val held = layout.top(anchor) + place(layout, anchorV, layout.cellHeight(anchor))
    return fingerY - least * (held - layout.first - layout.pitch) > 0
  }

  private fun beginZoom(x: Float, y: Float) {
    beside = -1
    isSettling = false
    if (!isZooming) {
      hang(x, y)
      zoom = settled.toFloat()
      pair = -1
      isZooming = true
      return
    }
    // Caught on its way, as on iOS: the pinch goes on around the photo it had, from where everything stands now.
    fingerX0 = x - panX
    offset = fingerY - y
  }

  private fun restScroll(level: Int, y: Float): Double = (holdY[level] - y).coerceIn(0.0, maxScroll(level))

  /**
   * How many whole cells a flow may stay to the side of where it lies. One that starts that many cells later looks the same, so
   * it never has further to go than half a cell, however far the fingers took it.
   */
  private fun aside(level: Int, y: Float): Int {
    val layout = layout(level)
    if (!layout.isFlow || holdsTop || restScroll(level, y) + metrics.readFrom < layout.first + layout.pitch) return 0
    val column = layout.visual(layout.at(holdX[level], holdY[level], false))
    return (panX / layout.pitch).roundToInt().coerceIn(-column, layout.cols - 1 - column)
  }

  private fun settle(to: Int, v: Float, vx: Float = 0f, vy: Float = 0f) {
    target = to
    if (reduced()) return finishZoom(to)
    springZoom.value = zoom
    springZoom.speed = v
    springZoom.target = to.toFloat()
    springX.value = panX
    springX.speed = vx.coerceIn(-3000f, 3000f)
    springY.value = fingerY
    springY.speed = vy.coerceIn(-4000f, 4000f)
    sideways = aside(to, fingerY + springY.speed * .1f)
    beside = to
    springX.target = sideways * layout(to).pitch
    // Moved along by the fingers it rolls out, and at either end of the list it comes back, all in the same movement.
    springY.target = (holdY[to] - restScroll(to, fingerY + springY.speed * .1f)).toFloat()
    isSettling = true
  }

  /** One finger moves the list while it is still settling. */
  fun carry(dy: Float) {
    if (!isSettling) return
    springY.value += dy
    springY.target = (holdY[target] - restScroll(target, springY.target + dy)).toFloat()
    fingerY = springY.value
  }

  private fun stopZoom() {
    isMorphing = false
    isZooming = false
    isSettling = false
    beyond = 1f
    panX = 0f
    pair = -1
    leaving.clear()
    zoom = settled.toFloat()
  }

  /** Ends a zoom where it is now, at the nearest level. */
  fun endZoom() = finishZoom(nearest())

  private fun finishZoom(level: Int) {
    if (!isZooming) return
    // What is still to be seen of the other level goes on fading, over this one. A stretch ends as the level itself.
    if (isMorphing) {
      // Nothing fades.
    } else if (pair < 0) {
      if (settled != level) leave(settled, 1f)
    } else if (level == pair) leave(pair + 1, blend) else if (level == pair + 1) leave(pair, 1 - blend)
    else leave(if (blend < .5f) pair else pair + 1, 1f)
    leaving.removeAll { it.level == level }
    val k = if (beside == level) sideways else aside(level, fingerY)
    beside = -1
    beyond = 1f
    panX = 0f
    settled = level
    zoom = level.toFloat()
    scroll = restScroll(level, fingerY)
    val x = holdX[level] + k * layout(level).pitch
    val y = (holdY[level] - scroll).toFloat()
    for (one in leaving) {
      val scale = layout(level).pitch / one.layout.pitch
      one.rest(x - one.holdX * scale, pinned(one.layout, scale, y - one.holdY * scale), scale, scroll)
      one.waited = 0f
    }
    if (k != 0) {
      // It lies a few cells to the side: from now on it starts there. The same picture, so the two change over unseen.
      val layout = layout(level)
      val position = layout.at(holdX[level], holdY[level], false)
      val old = Leaving(level, layout, 1f)
      val was = scroll
      layouts[level] = layout.shifted(layout.leadFor(position, layout.visual(position) + k))
      scroll = (scroll + layout(level).top(position) - layout.top(position)).coerceIn(0.0, maxScroll())
      old.rest(k * layout.pitch, -was, 1f, scroll)
      leaving.add(0, old)
    }
    pair = -1
    isMorphing = false
    isZooming = false
    isSettling = false
    jumpedTo = -1
    tick()
  }

  // ---- a frame

  private val pool = Array(Levels.count + 2) { DrawnGrid() }

  /** What to draw, the first at the bottom. Filled by [frame]. */
  val drawn: Array<DrawnGrid> get() = pool
  var drawnCount = 0
    private set
  private var moves = false

  private fun draw(
    layout: GridLayout, level: Int, scale: Float, x: Float, y: Double, alpha: Float, covers: Boolean, isMain: Boolean, scaleY: Float = scale,
    anchor: Int = -1, around: Float = 1f,
  ) {
    if (alpha >= .004f && drawnCount < pool.size) pool[drawnCount++].set(layout, level, scale, x, y, alpha, covers, isMain, scaleY, anchor, around)
  }

  /** Moves on by [seconds] and says what to draw. True while there is more to come without anybody doing anything. */
  fun frame(seconds: Float): Boolean {
    drawnCount = 0
    moves = false
    if (!hasPhotos) return false
    if (isSettling) settling(seconds)
    if (isZooming) zoomed(seconds) else rested(seconds)
    return moves || isSettling
  }

  private fun settling(seconds: Float) {
    springZoom.step(seconds)
    springX.step(seconds)
    springY.step(seconds)
    zoom = springZoom.value
    panX = springX.value
    fingerY = springY.value
    if (beyond > 1f) {
      // Quick, so that scrolling is back at once (iOS: about a quarter of a second from four times).
      beyond = 1 + (beyond - 1) * exp(-seconds * BEYOND_BACK)
      if (beyond < 1.006f) beyond = 1f
    }
    tick()
    if (beyond == 1f && abs(zoom - target) < .0015f && abs(springZoom.speed) < .03f && isNear(springX) && isNear(springY)) finishZoom(target)
  }

  private fun isNear(spring: FrameSpring) = abs(spring.value - spring.target) < .4f && abs(spring.speed) < 12f

  private fun rested(seconds: Float) {
    edge = headEnd
    draw(layout(), settled, 1f, 0f, -scroll, 1f, covers = false, isMain = true)
    for (i in leaving.indices.reversed()) {
      val one = leaving[i]
      if (one.moved(scroll) || !waits(one, seconds, settled)) one.value -= seconds / fade
      if (one.value <= 0f) leaving.removeAt(i)
      moves = true
    }
    for (i in leaving.indices) leaving[i].let { draw(it.layout, it.level, it.scale, it.x, it.y(scroll), smooth(it.value), covers = true, isMain = false) }
  }

  private fun zoomed(seconds: Float) {
    // Two layouts, both placed so that the held photo has the same size and is at the fingers.
    val a = floor(zoom).toInt().coerceIn(0, Levels.last - 1)
    val b = a + 1
    val pitch = pitchAt(zoom)
    val upper = layout(a)
    val lower = layout(b)
    val scaleA = pitch / upper.pitch
    val scaleB = pitch / lower.pitch
    if (a == 0 && upper.isShaped) return morph(upper, lower, scaleA, scaleB)
    isMorphing = false
    blend(a, (zoom - a).coerceIn(0f, 1f), seconds)
    val q = smooth(blend)
    val yA = originY(a, scaleA)
    val yB = originY(b, scaleB)
    // What is above the photos keeps its size and rides on the first section. No photo of either grid reaches under it.
    val edgeA = yA + upper.first * scaleA * beyond
    val edgeB = yB + lower.first * scaleB * beyond
    edge = (edgeA + (edgeB - edgeA) * q).toFloat()
    if (q > .001f) draw(lower, b, scaleB * beyond, originX(b, scaleB), yB, 1f, covers = false, isMain = true)
    // Over its own background, so the two are never seen through each other's gaps.
    if (q < .999f) draw(upper, a, scaleA * beyond, originX(a, scaleA), yA, 1 - q, covers = q > .001f, isMain = true)
    for (i in leaving.indices.reversed()) {
      val one = leaving[i]
      if (!waits(one, seconds, if (blend < .5f) a else b)) one.value -= seconds / fade
      if (one.value <= 0f) leaving.removeAt(i)
      moves = true
    }
    for (i in leaving.indices) {
      val one = leaving[i]
      val scale = pitch / one.layout.pitch
      val y = beyondY(one.layout, scale, pinned(one.layout, scale, fingerY - one.holdY * scale), one.holdY)
      draw(one.layout, one.level, scale * beyond, beyondX(heldX - one.holdX * scale), y, smooth(one.value), covers = true, isMain = false)
    }
  }

  /** Between three a row and one a row at each photo's own shape: no fade, the one grid stretches (see the class). */
  private var isMorphing = false

  private fun morph(near: GridLayout, far: GridLayout, scaleA: Float, scaleB: Float) {
    isMorphing = true
    leaving.clear()
    pair = 0
    val f = zoom.coerceIn(0f, 1f)
    val xA = originX(0, scaleA)
    val yA = originY(0, scaleA)
    val edgeA = yA + near.first * scaleA * beyond
    if (f <= .001f) {
      blend = 0f
      edge = edgeA.toFloat()
      draw(near, 0, scaleA * beyond, xA, yA, 1f, covers = false, isMain = true)
      return
    }
    // Seen through to the end it is three a row, so a pinch on to five takes it from there without a fade.
    blend = 1f
    val xB = originX(1, scaleB)
    val yB = originY(1, scaleB)
    // The pinched photo as each level has it here, the one at its shape and the other a square, both held under the fingers:
    // it goes from the one to the other, and the rest of the three-a-row grid hangs from it, stretched alike.
    val e = smooth(1 - f)
    val farW = far.cell * scaleB
    val w = farW + (near.cell * scaleA - farW) * e
    val h = farW + (near.cellHeight(anchor) * scaleA - farW) * e
    val farX = xB + far.left(anchor) * scaleB
    val x = farX + (xA + near.left(anchor) * scaleA - farX) * e
    val farY = yB + far.top(anchor) * scaleB
    val y = farY + (yA + near.top(anchor) * scaleA - farY) * e
    val scaleX = w / far.cell
    val scaleY = h / far.cell
    val edgeB = yB + far.first * scaleB
    edge = (edgeB + (edgeA - edgeB) * e).toFloat()
    if (f < HAND_OVER) draw(near, 0, scaleA, xA, yA, 1f, covers = false, isMain = true)
    draw(far, 1, scaleX, x - far.left(anchor) * scaleX, y - far.top(anchor) * scaleY, 1f, covers = false, isMain = true, scaleY, anchor, min(1f, f / HAND_OVER))
  }

  /** A level on its way out stays until the one under it has its pictures, for a moment. */
  private fun waits(one: Leaving, seconds: Float, under: Int): Boolean {
    if (one.value < .98f || one.waited >= WAIT || isReady(probe(under))) return false
    one.waited += seconds
    return true
  }

  /** The levels to have ready for where the zoom may go: those not drawn yet, at the place and size they would appear. */
  fun coming(level: Int, into: DrawnGrid): DrawnGrid {
    val layout = layout(level)
    // Seen at the swap it may still be smaller than it ends up.
    val scale = min(1f, pitchAt((level + zoom) / 2) / layout.pitch)
    into.set(layout, level, scale * beyond, originX(level, scale), originY(level, scale), 1f, covers = false, isMain = false)
    return into
  }

  /** Where a level would come to rest if it were zoomed to now, which near the ends of the list is elsewhere. */
  fun restOf(level: Int): Double = restScroll(level, fingerY)

  /** How far the fade between the two levels has gone, 0 to 1. */
  val blended: Float get() = smooth(blend)

  companion object {
    /** As the offset of an anchor: as [jumpTo] shows it. */
    const val UNDER_HEADER = Int.MIN_VALUE

    /** How many levels a pinch can go past the last one. */
    private const val GIVE = .16f

    /** Past the nearest level the fingers zoom on into the photo up to this many times its size (iOS `GridView.beyondMost`). */
    const val BEYOND_MOST = 4f

    /** How fast that springs back once they let go: what is left of it each second, as an exponent (iOS: 24). */
    private const val BEYOND_BACK = 24f

    /** The part of the way between two levels in which one becomes the other. */
    private const val SWAP_FROM = .18f
    private const val SWAP_OVER = .64f

    /** The share of the way from one a row to three in which one a row lies under the stretching grid (iOS `MorphLayer.handOver`). */
    const val HAND_OVER = .3f

    /** The longest one level waits for the pictures of the next, in seconds. */
    private const val WAIT = .5f
    private const val PAST = 16
    private const val TIMES = 1_000_000

    fun smooth(t: Float): Float = t * t * (3 - 2 * t)
  }
}
