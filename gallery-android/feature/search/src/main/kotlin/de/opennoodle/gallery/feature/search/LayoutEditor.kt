package de.opennoodle.gallery.feature.search

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetEntry
import de.opennoodle.gallery.core.rest.search.WidgetSize

/**
 * Edit mode's changes to the Filters page and the quick filters (search spec 4.3, 6.1 "Layout edits", 11.2; iOS `LayoutEditor`): each
 * one leaves the list in packed reading order and is saved at once as `searchLayout` through [save]. A change that changes nothing is
 * not saved, and a refused add to a full bar saves nothing. It works among what the page draws ([shown]) on the page's [columns] (two
 * at large text). Hide and Reset answer the layout before them, for their toast's Undo (A6); [restoreTo] puts it back.
 */
@Stable
class LayoutEditor(initial: SearchLayout, private val save: (SearchLayout) -> Unit) {
  var layout by mutableStateOf(initial)
    private set

  /** The page's widgets; all of them until the page says. */
  var shown: Set<SearchWidgetId> = SearchWidgetId.entries.toSet()
  var columns: Int = 4

  private val isShown: (SearchWidgetId) -> Boolean get() = { it in shown }

  // ---- Widgets

  /** A drop: the order the gap showed, sizes included. */
  fun arrange(order: List<WidgetEntry>) = change { it.arrange(order, columns, isShown) }

  fun move(id: SearchWidgetId, index: Int) = change { it.move(id, index, columns, isShown) }

  fun resize(id: SearchWidgetId, size: WidgetSize) = change { it.resize(id, size, columns, isShown) }

  /** A tap on the handle, and TalkBack's step: the next size by area, wrapping to the smallest. */
  fun stepSize(id: SearchWidgetId) = resize(id, layout.nextSize(id, isShown))

  /** Off the page into Hidden; its quick filter stays. The layout before, for Undo; null when nothing changed. */
  fun hide(id: SearchWidgetId): SearchLayout? = change { it.hide(id, columns, isShown) }

  /** Back from Hidden, at its default size, at the end. */
  fun restore(id: SearchWidgetId) = change { it.restore(id, columns, isShown) }

  /** The default widgets, sizes and quick filters; what a newer app stored stays after them. The layout before, for Undo. */
  fun reset(): SearchLayout? = change { it.reset() }

  /** Undo of a Hide or a Reset: the layout as it was, saved as it was (nothing stored, if nothing was). */
  fun restoreTo(before: SearchLayout) = commit(before)

  fun position(id: SearchWidgetId): SearchLayout.Position? = layout.position(id, isShown)

  // TalkBack's, Switch Access's and the keyboard's moves (5.3): where the widget stands now; null when nothing could move.

  fun moveEarlier(id: SearchWidgetId) = moving(id) { it.moveEarlier(id, columns, isShown) }

  fun moveLater(id: SearchWidgetId) = moving(id) { it.moveLater(id, columns, isShown) }

  fun moveToStart(id: SearchWidgetId) = moving(id) { it.moveToStart(id, columns, isShown) }

  fun moveToEnd(id: SearchWidgetId) = moving(id) { it.moveToEnd(id, columns, isShown) }

  private fun moving(id: SearchWidgetId, edit: (SearchLayout) -> SearchLayout?): SearchLayout.Position? {
    val next = edit(layout) ?: return null
    commit(next) ?: return null
    return position(id)
  }

  // ---- Quick filters

  /** The quick filters drawn here, in order. */
  val quick: List<SearchWidgetId> get() = layout.quickDrawn(isShown)

  val isQuickFull: Boolean get() = layout.isQuickFull(isShown)

  /** False when the bar is full (the page says why) or has it already: nothing is saved. */
  fun addQuick(id: SearchWidgetId): Boolean {
    val next = layout.addQuick(id, isShown) ?: return false
    commit(next)
    return true
  }

  fun removeQuick(id: SearchWidgetId) = change { it.removeQuick(id) }

  fun moveQuick(id: SearchWidgetId, index: Int) = change { it.moveQuick(id, index, isShown) }

  fun quickPosition(id: SearchWidgetId): SearchLayout.Position? =
    quick.indexOf(id).takeIf { it >= 0 }?.let { SearchLayout.Position(it + 1, quick.size) }

  fun quickEarlier(id: SearchWidgetId) = quickMove(id) { it - 1 }

  fun quickLater(id: SearchWidgetId) = quickMove(id) { it + 1 }

  fun quickToStart(id: SearchWidgetId) = quickMove(id) { 0 }

  fun quickToEnd(id: SearchWidgetId) = quickMove(id) { quick.size - 1 }

  private fun quickMove(id: SearchWidgetId, to: (Int) -> Int): SearchLayout.Position? {
    val now = quick
    val at = now.indexOf(id).takeIf { it >= 0 } ?: return null
    val index = to(at)
    if (index == at || index !in now.indices) return null
    moveQuick(id, index)
    return quickPosition(id)
  }

  // ---- Saving

  private fun change(edit: (SearchLayout) -> SearchLayout): SearchLayout? = commit(edit(layout))

  /** Saves [next]. Nothing that changes nothing. The layout before, or null when nothing changed. */
  private fun commit(next: SearchLayout): SearchLayout? {
    val now = layout
    if (next.widgets == now.widgets && next.hidden == now.hidden && next.quick == now.quick) return null
    layout = next
    save(next)
    return now
  }
}
