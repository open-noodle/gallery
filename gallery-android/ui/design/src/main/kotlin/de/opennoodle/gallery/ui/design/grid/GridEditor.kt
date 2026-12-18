package de.opennoodle.gallery.ui.design.grid

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.grid.GridEntry
import de.opennoodle.gallery.core.model.grid.GridHolder
import de.opennoodle.gallery.core.model.grid.GridId
import de.opennoodle.gallery.core.model.grid.WidgetGridLayout
import de.opennoodle.gallery.core.model.grid.WidgetSize

/**
 * Edit mode's changes to a page of widgets (moved from the Filters page's `LayoutEditor`, #1425; iOS `GridEditor`): each one leaves the
 * list in packed reading order and is saved at once through [save]. A change that changes nothing is not saved. It works among what the
 * page draws ([shown]) on the page's [columns] (two at large text). Hide and Reset answer the layout before them, for their toast's Undo;
 * [restoreTo] puts it back. A page's own operations go through [change] or [commit], so that they are saved the same way.
 */
@Stable
open class GridEditor<ID : GridId, L : GridHolder<ID, L>>(initial: L, shown: Set<ID>, private val save: (L) -> Unit) {
  var layout by mutableStateOf(initial)
    private set

  /** The page's widgets. */
  var shown: Set<ID> = shown
  var columns: Int = 4

  protected val isShown: (ID) -> Boolean get() = { it in shown }

  /** A drop: the order the gap showed, sizes included. */
  fun arrange(order: List<GridEntry<ID>>) = grid { it.arrange(order, columns, isShown) }

  fun move(id: ID, index: Int) = grid { it.move(id, index, columns, isShown) }

  fun resize(id: ID, size: WidgetSize) = grid { it.resize(id, size, columns, isShown) }

  /** A tap on the handle, and TalkBack's step: the next size by area, wrapping to the smallest. */
  fun stepSize(id: ID) = resize(id, layout.grid.nextSize(id, isShown))

  /** Off the page into Hidden. The layout before, for Undo; null when nothing changed. */
  fun hide(id: ID): L? = grid { it.hide(id, columns, isShown) }

  /** Back from Hidden, at its default size, at the end. */
  fun restore(id: ID) = grid { it.restore(id, columns, isShown) }

  /** The page's first-run layout; what a newer app stored stays after it. The layout before, for Undo. */
  fun reset(): L? = change { it.reset() }

  /** Undo of a Hide or a Reset: the layout as it was, saved as it was (nothing stored, if nothing was). */
  fun restoreTo(before: L) = commit(before)

  fun position(id: ID): WidgetGridLayout.Position? = layout.grid.position(id, isShown)

  // TalkBack's, Switch Access's and the keyboard's moves: where the widget stands now; null when nothing could move.

  fun moveEarlier(id: ID) = moving(id) { it.moveEarlier(id, columns, isShown) }

  fun moveLater(id: ID) = moving(id) { it.moveLater(id, columns, isShown) }

  fun moveToStart(id: ID) = moving(id) { it.moveToStart(id, columns, isShown) }

  fun moveToEnd(id: ID) = moving(id) { it.moveToEnd(id, columns, isShown) }

  private fun moving(id: ID, edit: (WidgetGridLayout<ID>) -> WidgetGridLayout<ID>?): WidgetGridLayout.Position? {
    val next = edit(layout.grid) ?: return null
    commit(layout.withGrid(next)) ?: return null
    return position(id)
  }

  private fun grid(edit: (WidgetGridLayout<ID>) -> WidgetGridLayout<ID>): L? = change { it.withGrid(edit(it.grid)) }

  // ---- Saving

  protected fun change(edit: (L) -> L): L? = commit(edit(layout))

  /** Saves [next]. Nothing that changes nothing. The layout before, or null when nothing changed. */
  protected fun commit(next: L): L? {
    val now = layout
    if (next.isSameArrangement(now)) return null
    layout = next
    save(next)
    return now
  }
}
