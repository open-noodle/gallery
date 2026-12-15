package de.opennoodle.gallery.feature.search

import androidx.compose.runtime.Stable
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.ui.design.grid.GridEditor

/**
 * Edit mode's changes to the Filters page and the quick filters (iOS `LayoutEditor`): the widget grid's [GridEditor] over
 * [SearchLayout], with the quick bar's own operations. Each change leaves the list in packed reading order and is saved at once as
 * `searchLayout` through [save]. A change that changes nothing is not saved, and a refused add to a full bar saves nothing. It works
 * among what the page draws ([shown]) on the page's [columns] (two at large text). Hide and Reset answer the layout before them, for
 * their toast's Undo; [restoreTo] puts it back.
 */
@Stable
class LayoutEditor(initial: SearchLayout, save: (SearchLayout) -> Unit) :
  GridEditor<SearchWidgetId, SearchLayout>(initial, SearchWidgetId.entries.toSet(), save) {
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
}
