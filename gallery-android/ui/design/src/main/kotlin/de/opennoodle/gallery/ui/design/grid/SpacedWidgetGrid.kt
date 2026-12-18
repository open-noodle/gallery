package de.opennoodle.gallery.ui.design.grid

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.grid.GridId
import de.opennoodle.gallery.core.model.grid.GridSpacing
import de.opennoodle.gallery.core.model.grid.PackedGridItem
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A page's spacing of its grid in dp, as `core:model`'s [GridSpacing] has it (the Collections page's, #1425). */
data class GridSpacingDp(val cell: Dp, val gap: Dp, val bandGap: Dp = 0.dp, val lead: Dp = 0.dp, val inset: Dp = 0.dp)

/** Where the grid drew each widget, in its own pixels: for edit mode's geometry. [bands]: each band's height as it measured itself. */
class GridPlacement<ID : GridId>(val width: Int, val bands: Map<ID, Int>)

/**
 * A page's grid of widgets whose bands measure themselves (the Collections page, #1425): a band takes the grid's whole width and is as
 * tall as it draws, a barrier the packer never fills across; cells stand [GridSpacingDp.inset] in from the sides, [GridSpacingDp.cell]
 * high, and rows are spaced by [GridSpacing]'s rule. Laid out in one pass, so that a page of bands alone stacks exactly as a column of
 * them. With [animate], a widget that moves goes there on `Snappy` (edit mode); otherwise it is placed at once. Tagged `<page>-grid`.
 */
@Composable
fun <ID : GridId> SpacedWidgetGrid(
  packed: List<PackedGridItem<ID>>,
  columns: Int,
  spacing: GridSpacingDp,
  page: String,
  modifier: Modifier = Modifier,
  animate: Boolean = false,
  onPlaced: ((GridPlacement<ID>) -> Unit)? = null,
  item: @Composable (PackedGridItem<ID>) -> Unit,
) {
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  val moving = remember { HashMap<ID, Animatable<IntOffset, AnimationVector2D>>() }
  val animated by rememberUpdatedState(animate)
  val placed by rememberUpdatedState(onPlaced)
  Layout(
    content = { for (p in packed) key(p.id) { item(p) } },
    modifier = modifier.testTag("$page-grid"),
  ) { measurables, constraints ->
    val width = constraints.maxWidth
    val px = GridSpacing(spacing.cell.toPx().toDouble(), spacing.gap.toPx().toDouble(), spacing.bandGap.toPx().toDouble(), spacing.lead.toPx().toDouble(), spacing.inset.toPx().toDouble())
    val rows = packed.maxOfOrNull { it.row + it.rows } ?: 0
    val heights = MutableList(rows) { px.cell }
    val isBand = MutableList(rows) { false }
    // Bands first: their heights place every row below them.
    val bandPlaceables = HashMap<Int, androidx.compose.ui.layout.Placeable>()
    val bands = HashMap<ID, Int>()
    packed.forEachIndexed { i, p ->
      if (!p.isBand || i >= measurables.size) return@forEachIndexed
      val placeable = measurables[i].measure(Constraints(minWidth = width, maxWidth = width))
      bandPlaceables[i] = placeable
      bands[p.id] = placeable.height
      heights[p.row] = placeable.height.toDouble()
      isBand[p.row] = true
    }
    val tops = px.tops(heights, isBand)
    fun bottom(row: Int) = tops[row] + heights[row]
    val targets = ArrayList<IntOffset>(packed.size)
    val placeables: List<androidx.compose.ui.layout.Placeable?> = packed.mapIndexed { i, p ->
      if (i >= measurables.size) return@mapIndexed null
      val y = tops[p.row].roundToInt()
      if (p.isBand) {
        targets += IntOffset(px.bandX.roundToInt(), y)
        bandPlaceables[i]
      } else {
        val x = px.x(p.column, columns, width.toDouble()).roundToInt()
        val right = (px.x(p.column, columns, width.toDouble()) + px.width(p.columns, columns, width.toDouble())).roundToInt()
        val h = (bottom(p.row + p.rows - 1).roundToInt() - y).coerceAtLeast(0)
        targets += IntOffset(x, y)
        measurables[i].measure(Constraints.fixed((right - x).coerceAtLeast(0), h))
      }
    }
    val total = if (rows == 0) 0 else bottom(rows - 1).roundToInt()
    layout(width, total) {
      placed?.invoke(GridPlacement(width, bands))
      packed.forEachIndexed { i, p ->
        val placeable = placeables.getOrNull(i) ?: return@forEachIndexed
        val target = targets[i]
        val now = moving.getOrPut(p.id) { Animatable(target, IntOffset.VectorConverter) }
        if (now.targetValue != target) {
          scope.launch { if (animated) now.animateTo(target, policy.movement(Spring.Snappy)) else now.snapTo(target) }
        }
        // Mirrored right to left: the first column at the start.
        placeable.placeRelative(if (animated) now.value else target)
      }
    }
  }
}
