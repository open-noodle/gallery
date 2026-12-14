package de.opennoodle.gallery.feature.shell

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp

internal val DockSide = 20.dp
internal val TabHeight = 64.dp
internal val RowHeight = 46.dp
internal val RowGap = 10.dp
internal val FoldSize = 56.dp
private val HighlightInset = 4.dp

/**
 * What a label leaves free of its place on each side. The highlight's corners are half its height round, so at the foot of a
 * label they come in some 9dp: a label as wide as [HighlightInset] allowed ("Bibliothek") touched them. This keeps a full-width
 * label [LabelClearance] clear of the curve; a longer one shrinks.
 */
internal val LabelSide = 10.dp

/** The least room between a label's lower corners and the highlight's curve. */
internal val LabelClearance = 5.dp

/** The bar's own curve, [HighlightInset] in: the highlight's corners run along the bar's. */
internal val HighlightRadius = TabHeight / 2 - HighlightInset

/** A phone's dock on a wide screen, and a tablet's, which is small enough to stay. */
internal val DockWidth = 560.dp
internal val SteadyDockWidth = 480.dp

/**
 * Where the dock's pieces are, in pixels of its box, from its start. All of it hangs on three values: [fold] from the two
 * rows (0) to one (1), and [searching] while search has the row to itself. [places] counts the search button.
 */
internal class DockGeometry(val width: Float, val places: Int, private val hasSearch: Boolean, density: Float) {
  private val tabHeight = TabHeight.value * density
  private val rowHeight = RowHeight.value * density
  private val gap = RowGap.value * density
  private val circle = FoldSize.value * density
  private val inset = HighlightInset.value * density
  private val beyond = HIGHLIGHT_BEYOND * density

  val height = tabHeight + gap + rowHeight
  val slot = width / places

  private fun barHeight(fold: Float) = mix(tabHeight, circle, fold)

  /** The pill of the tabs, and the circle it becomes. */
  fun tabs(fold: Float) = Rect(0f, height - barHeight(fold), mix(width, circle, fold), height)

  /** The last place, which leaves the pill and becomes a circle of its own. In search it goes. */
  fun search(fold: Float, searching: Float) = Rect(
    mix(width - slot, width - circle + searching * circle, fold), height - barHeight(fold), width + searching * circle * .4f, height,
  )

  /** Years, Months, All. Without a search button it reaches the end of the dock, as it does in search. */
  fun row(fold: Float, searching: Float): Rect {
    val top = mix(0f, height - circle / 2 - rowHeight / 2, fold)
    val end = mix(width - circle - gap, width, if (hasSearch) searching else 1f)
    return Rect(mix(0f, circle + gap, fold), top, mix(width, end, fold), top + rowHeight)
  }

  /** What a finger can press of one place. The tabs meet in the circle. */
  fun place(index: Int, fold: Float): Rect {
    val last = hasSearch && index == places - 1
    val center = mix(slot * (index + .5f), if (last) width - circle / 2 else circle / 2, fold)
    val half = mix(slot, circle, fold) / 2
    return Rect(center - half, height - barHeight(fold), center + half, height)
  }

  /** The highlight under the selected tab, [at] a place or between two. It shrinks away into the circle. */
  fun highlight(at: Float, fold: Float): Rect {
    // As wide as its place and a little more, so that a label filling its place has room on both sides; never out of the bar.
    val center = at * slot * (1 - fold) + slot / 2
    val half = slot / 2 + beyond
    val end = tabs(fold).right - inset
    return Rect((center - half).coerceIn(inset, end), height - tabHeight + inset, (center + half).coerceIn(inset, end), height - inset)
  }
}

/** dp beyond its place on each side. */
private const val HIGHLIGHT_BEYOND = 6f

internal fun mix(a: Float, b: Float, f: Float) = a + (b - a) * f
