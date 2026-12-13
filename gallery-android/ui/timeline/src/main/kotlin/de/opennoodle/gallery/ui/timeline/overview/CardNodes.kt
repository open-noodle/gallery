package de.opennoodle.gallery.ui.timeline.overview

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionItemInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.roundToInt

/**
 * The cards for a screen reader, a keyboard and Switch Access: each card a button, with an action per bar on it; the years over
 * months as headings; the scrubber as something to adjust. An id is a date, so what is focused stays focused when the list changes.
 */
internal class CardNodes(private val view: CardsView) : ExploreByTouchHelper(view) {
  private val scroll get() = view.scroll
  private val painter get() = view.painter
  private val bounds = Rect()

  fun changed() = invalidateRoot()

  // Months are counted from year 0, headings are -1 - year: both are far from the two ids that are not dates.
  private fun idOf(card: Card) = if (card.isHeading) HEADINGS + card.span.year else CARDS + card.key
  private fun keyOf(id: Int) = if (id >= HEADINGS) -1 - (id - HEADINGS) else id - CARDS

  private fun indexOf(id: Int): Int = if (id < CARDS) -1 else scroll.places?.indexOf(keyOf(id)) ?: -1

  override fun getVisibleVirtualViews(out: MutableList<Int>) {
    val places = scroll.places ?: return
    if (!scroll.hasCards) return
    if (view.scrubber.isUseful) out += SCRUBBER
    // What the header covers wholly is not to be read.
    var k = places.firstEndingAfter(scroll.y + scroll.head)
    while (k < places.cards.size && places.cards[k].y < scroll.y + view.height) out += idOf(places.cards[k++])
  }

  internal fun visible(): List<Int> = ArrayList<Int>().also(::getVisibleVirtualViews)

  override fun getVirtualViewAt(x: Float, y: Float): Int {
    if (!scroll.hasCards) return INVALID_ID
    if (view.scrubber.isUseful) {
      view.scrubber.bounds(bounds)
      if (bounds.contains(x.roundToInt(), y.roundToInt())) return SCRUBBER
    }
    val card = scroll.at(if (painter.rtl) view.width - x else x, y) ?: return INVALID_ID
    return idOf(card)
  }

  internal fun at(x: Float, y: Float) = getVirtualViewAt(x, y)

  override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
    if (!scroll.hasCards) return
    node.isScrollable = scroll.most > 0f
    if (scroll.y < scroll.most) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
    if (scroll.y > 0f) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
    val index = scroll.index ?: return
    val count = if (view.yearly) index.years.size else index.months.size
    node.setCollectionInfo(CollectionInfoCompat.obtain((count + scroll.columns - 1) / scroll.columns, scroll.columns, false))
  }

  override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
    val words = view.words
    if (id == SCRUBBER) {
      node.className = "android.widget.SeekBar"
      node.contentDescription = words?.scrubber.orEmpty()
      node.stateDescription = view.scrubber.description
      node.rangeInfo = RangeInfoCompat(RangeInfoCompat.RANGE_TYPE_PERCENT, 0f, 100f, scroll.fraction * 100)
      node.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
      node.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
      node.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS)
      view.scrubber.bounds(bounds)
      place(node)
      return
    }
    val k = indexOf(id)
    val places = scroll.places
    if (k < 0 || places == null || words == null) {
      node.contentDescription = ""
      bounds.set(0, 0, 1, 1)
      place(node)
      return
    }
    val card = places.cards[k]
    val x = painter.left(k)
    val y = card.y - scroll.y
    bounds.set(x.roundToInt(), y.roundToInt(), (x + card.w).roundToInt(), (y + card.h).roundToInt())
    place(node)
    if (card.isHeading) {
      node.isHeading = true
      node.contentDescription = words.entry(words.year(card.span.year), card.span.count)
      return
    }
    node.className = "android.widget.Button"
    node.contentDescription = words.card(if (view.yearly) words.year(card.span.year) else words.monthAndYear(card.span), card.span.count, view.yearly)
    node.isFocusable = true
    node.isClickable = true
    node.addAction(AccessibilityActionCompat.ACTION_CLICK)
    node.setCollectionItemInfo(CollectionItemInfoCompat.obtain(card.index / scroll.columns, 1, card.index % scroll.columns, 1, false))
    painter.entries(card).forEachIndexed { at, (label, _) -> node.addAction(AccessibilityActionCompat(ENTRIES + at, label)) }
  }

  private fun place(node: AccessibilityNodeInfoCompat) {
    // Something must be there, or the helper refuses.
    if (bounds.isEmpty) bounds.set(bounds.left, bounds.top, bounds.left + 1, bounds.top + 1)
    @Suppress("DEPRECATION")
    node.setBoundsInParent(bounds)
  }

  override fun onPopulateEventForVirtualView(id: Int, event: AccessibilityEvent) {
    event.contentDescription = if (id == SCRUBBER) view.words?.scrubber.orEmpty() else scroll.places?.cards?.getOrNull(indexOf(id))?.let {
      val words = view.words
      if (words == null) "" else words.entry(if (view.yearly || it.isHeading) words.year(it.span.year) else words.monthAndYear(it.span), it.span.count)
    }.orEmpty()
  }

  override fun onVirtualViewKeyboardFocusChanged(id: Int, hasFocus: Boolean) {
    if (!hasFocus) return
    scroll.places?.cards?.getOrNull(indexOf(id))?.let(view::reveal)
  }

  override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
    if (id == SCRUBBER) {
      when (action) {
        AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> view.scrubber.step(1, view.ended())
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> view.scrubber.step(-1, view.ended())
        android.R.id.accessibilityActionSetProgress -> {
          val to = arguments?.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE, -1f) ?: -1f
          if (to !in 0f..100f) return false
          view.scrubTo(to / 100)
        }
        else -> return false
      }
      invalidateVirtualView(SCRUBBER)
      return true
    }
    val card = scroll.places?.cards?.getOrNull(indexOf(id)) ?: return false
    if (card.isHeading) return false
    if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
      view.openFrom(card, card.span.start)
      return true
    }
    val entry = painter.entries(card).getOrNull(action - ENTRIES) ?: return false
    view.openFrom(card, entry.second)
    return true
  }

  companion object {
    const val SCRUBBER = 1
    private const val CARDS = 1_000
    private const val HEADINGS = 10_000_000
    private const val ENTRIES = 0x100_0000
  }
}
