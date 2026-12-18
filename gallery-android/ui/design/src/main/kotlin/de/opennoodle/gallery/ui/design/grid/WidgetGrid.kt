package de.opennoodle.gallery.ui.design.grid

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.grid.GridId
import de.opennoodle.gallery.core.model.grid.PackedGridItem
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/**
 * A page's grid of widgets (moved from the Filters page, #1425): each widget at its packed cell, [cell] high with [gap] between, the
 * columns sharing the width. A band's row is as tall as [bandHeights] gives it, its width the grid's; every other row is [cell]. A
 * widget that moves or changes size goes there on `Snappy`. [inset] leaves room on every side, for edit mode's badges to take their
 * touches in; [grow] widens each slot past its cells on every side, for the badges' own layer. Tagged `<page>-grid`, or `<page>-badges`
 * when it grows.
 */
@Composable
fun <ID : GridId> WidgetGrid(
  packed: List<PackedGridItem<ID>>,
  columns: Int,
  cell: Dp,
  page: String,
  gap: Dp = 8.dp,
  inset: Dp = 0.dp,
  grow: Dp = 0.dp,
  bandHeights: Map<ID, Dp> = emptyMap(),
  item: @Composable (PackedGridItem<ID>, Modifier) -> Unit,
) {
  val policy = LocalMotionPolicy.current
  BoxWithConstraints(Modifier.fillMaxWidth().testTag(if (grow > 0.dp) "$page-badges" else "$page-grid")) {
    val pitch = (maxWidth - inset * 2 + gap) / columns
    val rows = packed.maxOfOrNull { it.row + it.rows } ?: 0
    // What each row taller than a cell adds (a band's), by row; nothing without bands, so the rows are exactly (cell + gap) apart.
    val taller = HashMap<Int, Dp>()
    for (p in packed) if (p.isBand) bandHeights[p.id]?.let { taller[p.row] = it - cell }
    fun above(row: Int): Dp = if (taller.isEmpty()) 0.dp else taller.filterKeys { it < row }.values.fold(0.dp) { a, b -> a + b }
    val total = if (rows == 0) 0.dp else cell * rows + gap * (rows - 1) + above(rows)
    val height by animateDpAsState(total, policy.movement(Spring.Snappy), label = "grid")
    Box(Modifier.fillMaxWidth().height(height + inset * 2)) {
      for (p in packed) key(p.id) {
        val x by animateDpAsState(pitch * p.column, policy.movement(Spring.Snappy), label = "x")
        val y by animateDpAsState((cell + gap) * p.row + above(p.row), policy.movement(Spring.Snappy), label = "y")
        val w by animateDpAsState(pitch * p.columns - gap, policy.movement(Spring.Snappy), label = "w")
        val h by animateDpAsState((cell + gap) * p.rows - gap + above(p.row + p.rows) - above(p.row), policy.movement(Spring.Snappy), label = "h")
        item(p, Modifier.offset { IntOffset((inset + x - grow).roundToPx(), (inset + y - grow).roundToPx()) }.size(w + grow * 2, h + grow * 2))
      }
    }
  }
}
