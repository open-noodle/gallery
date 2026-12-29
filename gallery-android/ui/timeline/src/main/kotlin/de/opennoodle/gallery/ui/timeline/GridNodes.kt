package de.opennoodle.gallery.ui.timeline

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionItemInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import de.opennoodle.gallery.core.api.IndexSnapshot
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The grid for a screen reader, a keyboard and Switch Access.
 *
 * Photos are found one by one while they are large enough to touch, with their place in the grid; on denser levels the months and
 * years are, which is what can be told apart there, and zooming in is an action of the grid. An id belongs to a row and not to a
 * place, so what is focused stays focused when the list changes around it, also when a photo is uploaded.
 */
internal class GridNodes(private val view: TimelineView) : ExploreByTouchHelper(view) {
  private val model get() = view.model
  private val words get() = view.words

  // Ids of rows, handed out as they are first seen.
  private val ids = RowMap<IntArray>()
  private val rows = ArrayList<Long>()
  private val rowsHigh = ArrayList<Long>()

  private fun idOf(snapshot: IndexSnapshot, position: Int): Int {
    val high = snapshot.keyHigh(position)
    val low = snapshot.keyLow(position)
    ids.get(high, low)?.let { return it[0] }
    val id = FIRST_ROW + rows.size
    rows += low
    rowsHigh += high
    ids.put(high, low, intArrayOf(id))
    return id
  }

  /** -1 when the row is not in the list any more. Near what is on screen first: the rest of a long list is a scan. */
  private fun positionOf(id: Int): Int {
    val snapshot = model.snapshot ?: return -1
    if (id < FIRST_ROW || id - FIRST_ROW >= rows.size) return -1
    val low = rows[id - FIRST_ROW]
    val high = rowsHigh[id - FIRST_ROW]
    if (!model.hasPhotos) return -1
    val a = max(0, model.topPosition() - NEAR)
    val b = min(snapshot.size - 1, model.bottomPosition() + NEAR)
    for (i in a..b) if (snapshot.keyLow(i) == low && snapshot.keyHigh(i) == high) return i
    for (i in 0 until snapshot.size) if (snapshot.keyLow(i) == low && snapshot.keyHigh(i) == high) return i
    return -1
  }

  private fun isPeriod(id: Int) = id in FIRST_PERIOD until FIRST_ROW

  // A period's id is its date, so that it stays the same too.
  private fun periodId(layout: GridLayout, day: Int): Int = FIRST_PERIOD + Math.floorMod(periodOf(day, layout.period) + layout.period.ordinal * PERIODS, FIRST_ROW - FIRST_PERIOD)

  private class Span(val first: Int, val until: Int)

  private fun spanOf(id: Int): Span? {
    val snapshot = model.snapshot ?: return null
    val layout = model.layout()
    val starts = if (layout.isFlow) layout.marks else layout.starts
    for (k in starts.indices) if (periodId(layout, snapshot.days[starts[k]]) == id) {
      return Span(starts[k], if (layout.isFlow) layout.markEnd(k) else layout.end(k))
    }
    return null
  }

  private val hasTiles get() = model.settled <= Levels.TOUCHED

  // ---- what there is

  override fun getVisibleVirtualViews(out: MutableList<Int>) {
    val snapshot = model.snapshot ?: return
    if (!model.hasPhotos || model.isZooming) return
    if (view.scrubber.isUseful) out += SCRUBBER
    val layout = model.layout()
    val a = layout.at(if (layout.rtl) view.width.toFloat() else 0f, model.scroll + model.metrics.topInset, false)
    val b = layout.at(if (layout.rtl) 0f else view.width.toFloat(), model.scroll + view.height, false)
    if (hasTiles) {
      var section = -1
      for (i in a..b) {
        if (layout.arrangement == Arrangement.Headings) {
          val here = layout.sectionOf(i)
          if (here != section && layout.tops[here] + layout.header > model.scroll) out += periodId(layout, snapshot.days[layout.starts[here]])
          section = here
        }
        out += idOf(snapshot, i)
      }
      if (layout.isFlow) addChips(layout, snapshot, out)
    } else if (layout.isFlow) {
      addChips(layout, snapshot, out)
    } else {
      for (s in layout.sectionOf(a)..layout.sectionOf(b)) out += periodId(layout, snapshot.days[layout.starts[s]])
    }
  }

  private fun addChips(layout: GridLayout, snapshot: IndexSnapshot, out: MutableList<Int>) {
    val chips = view.painter.chips(layout, snapshot)
    for (k in chips.indices) {
      val middle = view.painter.chipMiddle(layout, chips, k)
      if (view.painter.chipAlpha(layout, chips, k) > .5f && middle in view.painter.chipHeight..view.height - view.painter.chipHeight) {
        out += periodId(layout, snapshot.days[layout.marks[chips[k].mark]])
      }
    }
  }

  override fun getVirtualViewAt(x: Float, y: Float): Int {
    val snapshot = model.snapshot ?: return INVALID_ID
    if (!model.hasPhotos || model.isZooming) return INVALID_ID
    if (view.scrubber.isUseful && scrubberBounds().contains(x.roundToInt(), y.roundToInt())) return SCRUBBER
    val layout = model.layout()
    val chips = view.painter.chips(layout, snapshot)
    for (k in chips.indices) {
      val chip = chips[k]
      if (view.painter.chipAlpha(layout, chips, k) <= .5f) continue
      val middle = view.painter.chipMiddle(layout, chips, k)
      val half = max(view.painter.chipHeight, TOUCH * model.metrics.dp) / 2
      if (y !in middle - half..middle + half) continue
      val left = view.painter.chipLeft(chip)
      if (x in left..left + chip.width) return periodId(layout, snapshot.days[layout.marks[chip.mark]])
    }
    val heading = view.headingAt(y)
    if (heading >= 0) return periodId(layout, snapshot.days[layout.starts[heading]])
    val position = layout.at(x, model.scroll + y, true)
    if (position < 0) return INVALID_ID
    if (hasTiles) return idOf(snapshot, position)
    // Ranked by relevance: no months or years. The grid itself is found, and it offers to zoom in.
    if (layout.isFlow && layout.marks.isEmpty()) return INVALID_ID
    val start = if (layout.isFlow) layout.marks[layout.markOf(position)] else layout.starts[layout.sectionOf(position)]
    return periodId(layout, snapshot.days[start])
  }

  internal fun visible(out: MutableList<Int>) = getVisibleVirtualViews(out)

  internal fun at(x: Float, y: Float): Int = getVirtualViewAt(x, y)

  // ---- what each is

  override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
    if (!model.hasPhotos) return
    val layout = model.layout()
    node.className = GRID
    node.isScrollable = true
    var rowCount = 0
    for (s in 0 until layout.sections) rowCount += layout.rows(s)
    node.setCollectionInfo(CollectionInfoCompat.obtain(rowCount, layout.cols, false, CollectionInfoCompat.SELECTION_MODE_MULTIPLE))
    if (model.scroll > 0) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
    if (model.scroll < model.maxScroll()) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
    val words = words ?: return
    if (view.canZoomIn) node.addAction(AccessibilityActionCompat(ZOOM_IN, words.zoomIn))
    if (view.canZoomOut) node.addAction(AccessibilityActionCompat(ZOOM_OUT, words.zoomOut))
  }

  override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
    val snapshot = model.snapshot
    val words = words
    val bounds = Rect()
    if (snapshot == null || words == null || !model.hasPhotos) return nothing(node, bounds)
    when {
      id == SCRUBBER -> scrubber(node, words)
      isPeriod(id) -> spanOf(id)?.let { period(node, snapshot, it, words) } ?: nothing(node, bounds)
      else -> positionOf(id).let { if (it >= 0) tile(node, snapshot, it, words) else nothing(node, bounds) }
    }
  }

  /** It has gone between being found and being asked for. */
  @Suppress("DEPRECATION")
  private fun nothing(node: AccessibilityNodeInfoCompat, bounds: Rect) {
    node.contentDescription = ""
    bounds.set(0, 0, 1, 1)
    node.setBoundsInParent(bounds)
    node.isVisibleToUser = false
  }

  @Suppress("DEPRECATION")
  private fun tile(node: AccessibilityNodeInfoCompat, snapshot: IndexSnapshot, position: Int, words: GridWords) {
    val layout = model.layout()
    val high = snapshot.keyHigh(position)
    val low = snapshot.keyLow(position)
    val date = words.full(LocalDate.ofEpochDay(snapshot.days[position].toLong()))
    val isSelected = view.isSelected(position)
    node.className = IMAGE
    node.contentDescription = tileLabel(snapshot.flags[position], date, view.facts?.get(high, low), view.uploads.state(high, low), view.rules, words)
    val x = layout.left(position)
    val y = (layout.top(position) - model.scroll).toFloat()
    node.setBoundsInParent(Rect(x.roundToInt(), y.roundToInt(), (x + layout.cell).roundToInt(), (y + layout.cellHeight(position)).roundToInt()))
    node.setCollectionItemInfo(CollectionItemInfoCompat.obtain(layout.rowOf(position), 1, layout.slot(position) % layout.cols, 1, false, isSelected))
    node.isSelected = isSelected
    node.isCheckable = view.selection.size > 0
    node.isChecked = isSelected
    node.isFocusable = true
    node.isClickable = true
    node.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, if (view.selection.size > 0 && view.isSelectable) (if (isSelected) words.deselect else words.select) else words.open))
    if (view.isSelectable) {
      node.isLongClickable = true
      node.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK, if (isSelected) words.deselect else words.select))
      node.addAction(AccessibilityActionCompat(SELECT, if (isSelected) words.deselect else words.select))
    }
  }

  @Suppress("DEPRECATION")
  private fun period(node: AccessibilityNodeInfoCompat, snapshot: IndexSnapshot, span: Span, words: GridWords) {
    val layout = model.layout()
    val date = LocalDate.ofEpochDay(snapshot.days[span.first].toLong())
    val name = when (layout.period) {
      Period.Day -> words.full(date)
      Period.Month -> words.monthAndYear(date)
      Period.Year -> words.year(date)
    }
    node.contentDescription = name + ", " + words.photos(span.until - span.first)
    node.isHeading = true
    val bounds = Rect()
    val painter = view.painter
    if (layout.isFlow) {
      val chips = painter.chips(layout, snapshot)
      var found = false
      for (k in chips.indices) if (layout.marks[chips[k].mark] == span.first) {
        val left = painter.chipLeft(chips[k])
        val middle = painter.chipMiddle(layout, chips, k)
        val half = max(painter.chipHeight, TOUCH * model.metrics.dp) / 2
        bounds.set(left.roundToInt(), (middle - half).roundToInt(), (left + chips[k].width).roundToInt(), (middle + half).roundToInt())
        found = true
      }
      if (!found) bounds.set(0, rowTop(layout, span.first), view.width, rowTop(layout, span.until - 1) + layout.cellHeight(span.until - 1).roundToInt())
    } else if (layout.arrangement == Arrangement.Headings) {
      val top = (layout.tops[layout.sectionOf(span.first)] - model.scroll).roundToInt()
      bounds.set(0, top, view.width, top + layout.header.roundToInt())
    } else {
      bounds.set(0, rowTop(layout, span.first), view.width, rowTop(layout, span.until - 1) + layout.cellHeight(span.until - 1).roundToInt())
    }
    // What is off the screen cannot be touched, and what is taller than it is all of it.
    bounds.top = max(bounds.top, 0)
    bounds.bottom = min(max(bounds.bottom, bounds.top + 1), view.height)
    node.setBoundsInParent(bounds)
    if (view.isSelectable) {
      val all = painter.isAllSelected(snapshot, span.first, span.until)
      node.isCheckable = true
      node.isChecked = all
      node.isClickable = true
      node.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, if (all) words.deselect else words.selectPeriod(name)))
    }
  }

  private fun rowTop(layout: GridLayout, position: Int) = (layout.top(position) - model.scroll).toFloat().coerceIn(-10_000f, 10_000f).roundToInt()

  @Suppress("DEPRECATION")
  private fun scrubber(node: AccessibilityNodeInfoCompat, words: GridWords) {
    node.className = SEEK_BAR
    node.contentDescription = words.scrubber
    node.stateDescription = view.scrubber.description
    node.setRangeInfo(RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_PERCENT, 0f, 100f, view.scrubbedFraction * 100))
    node.setBoundsInParent(scrubberBounds())
    node.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS)
    if (view.scrubbedFraction < 1f) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
    if (view.scrubbedFraction > 0f) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
  }

  private fun scrubberBounds(): Rect {
    val width = (TOUCH * model.metrics.dp).roundToInt()
    val left = if (model.metrics.rtl) 0 else view.width - width
    val top = view.scrubTop.roundToInt()
    return Rect(left, top, left + width, max(top + 1, view.scrubBottom.roundToInt()))
  }

  // ---- what can be done

  override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
    if (!model.hasPhotos) return false
    if (id == SCRUBBER) return when (action) {
      AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> scrubbed { view.scrubStep(1) }
      AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> scrubbed { view.scrubStep(-1) }
      android.R.id.accessibilityActionSetProgress -> scrubbed {
        val percent = arguments?.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE) ?: 0f
        view.scrubber.start(view.scrubber.handleY)
        view.scrubber.move(view.scrubTop + (view.scrubBottom - view.scrubTop) * percent / 100)
        view.scrubber.end(view.clock())
        view.invalidate()
      }
      else -> false
    }
    if (isPeriod(id)) {
      val span = spanOf(id) ?: return false
      if (action != AccessibilityNodeInfoCompat.ACTION_CLICK || !view.isSelectable) return false
      view.selectSpan(span.first, span.until)
      return true
    }
    val position = positionOf(id)
    if (position < 0) return false
    return when (action) {
      AccessibilityNodeInfoCompat.ACTION_CLICK -> true.also { view.tapped(position) }
      AccessibilityNodeInfoCompat.ACTION_LONG_CLICK, SELECT -> view.isSelectable.also { if (it) view.toggle(position) }
      else -> false
    }
  }

  private inline fun scrubbed(act: () -> Unit): Boolean {
    act()
    invalidateVirtualView(SCRUBBER)
    sendEventForVirtualView(SCRUBBER, AccessibilityEvent.TYPE_VIEW_SELECTED)
    return true
  }

  /** The grid's own actions, which the helper leaves to it. */
  override fun performAccessibilityAction(host: android.view.View, action: Int, arguments: Bundle?): Boolean = when (action) {
    ZOOM_IN -> view.canZoomIn.also { if (it) view.zoomIn() }
    ZOOM_OUT -> view.canZoomOut.also { if (it) view.zoomOut() }
    else -> super.performAccessibilityAction(host, action, arguments)
  }

  override fun onPopulateEventForVirtualView(id: Int, event: AccessibilityEvent) {
    val snapshot = model.snapshot
    val words = words
    val position = if (id == SCRUBBER || isPeriod(id)) -1 else positionOf(id)
    event.contentDescription = when {
      words == null || snapshot == null -> ""
      id == SCRUBBER -> view.scrubber.description
      position >= 0 -> words.full(LocalDate.ofEpochDay(snapshot.days[position].toLong()))
      else -> ""
    }
    event.className = if (id == SCRUBBER) SEEK_BAR else IMAGE
  }

  // ---- what changed

  /** Other photos, or elsewhere. */
  fun changed() = invalidateRoot()

  /** The same ones look different. */
  fun contentChanged() = invalidateRoot()

  /** A row another one stands for now keeps its id, and with it the focus. */
  fun listChanged(before: IndexSnapshot, now: IndexSnapshot) {
    val focused = accessibilityFocusedVirtualViewId
    if (focused >= FIRST_ROW && focused - FIRST_ROW < rows.size && now.successors.size > 0) {
      val at = focused - FIRST_ROW
      val next = now.successors.of(de.opennoodle.gallery.core.model.RowKey(rowsHigh[at], rows[at]))
      if (next != null && before !== now) {
        ids.put(next.high, next.low, intArrayOf(focused))
        rows[at] = next.low
        rowsHigh[at] = next.high
      }
    }
    invalidateRoot()
  }

  fun positionChanged(snapshot: IndexSnapshot, position: Int) {
    if (hasTiles && position < snapshot.size) invalidateVirtualView(idOf(snapshot, position))
  }

  /** A key moved to a photo. */
  fun focus(position: Int) {
    val snapshot = model.snapshot ?: return
    if (hasTiles && position in 0 until snapshot.size) sendEventForVirtualView(idOf(snapshot, position), AccessibilityEvent.TYPE_VIEW_FOCUSED)
  }

  companion object {
    private const val SCRUBBER = 0
    private const val FIRST_PERIOD = 1
    private const val FIRST_ROW = 1 shl 24

    /** Months of three thousand years, so that a day, a month and a year never share an id. */
    private const val PERIODS = 4_000_000
    private const val NEAR = 400
    private const val TOUCH = 48f
    private const val GRID = "android.widget.GridView"
    private const val IMAGE = "android.widget.ImageView"
    private const val SEEK_BAR = "android.widget.SeekBar"
    val SELECT = de.opennoodle.gallery.ui.timeline.R.id.timeline_select
    val ZOOM_IN = de.opennoodle.gallery.ui.timeline.R.id.timeline_zoom_in
    val ZOOM_OUT = de.opennoodle.gallery.ui.timeline.R.id.timeline_zoom_out
  }
}
