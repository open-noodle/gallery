package de.opennoodle.gallery.ui.design.grid

import de.opennoodle.gallery.core.model.grid.GridWidget
import de.opennoodle.gallery.core.model.grid.WidgetSize

/**
 * What a page of widgets says in edit mode, and the prefix of its test tags (`filters` gives `filters-grid`, `filters-reset`). Each page
 * passes its own: the Filters page passes exactly the words and tags it had before the engine was shared (#1425).
 */
class GridWords(
  /** The test tags' prefix. */
  val page: String,
  /** A widget's name, from its key. */
  val name: (GridWidget) -> String,
  /** "Medium · 4×2", on [columns] columns. */
  val sizeLabel: (size: WidgetSize, columns: Int) -> String,
  /** "Medium, 4 by 2", for TalkBack. */
  val sizeSpoken: (size: WidgetSize, columns: Int) -> String,
  /** The menu's first item: "Edit Filters". */
  val editPage: String,
  val size: String,
  val hide: String,
  /** The row below the grid: "Reset Layout…". */
  val resetAsk: String,
)
