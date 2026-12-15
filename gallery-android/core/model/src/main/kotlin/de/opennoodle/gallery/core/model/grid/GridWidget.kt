package de.opennoodle.gallery.core.model.grid

// The widget grid's ids and their layout facts, for every page arranged as a grid of widgets (the Filters page, and the Collections
// page of #1425). The engine never names a widget: each page's id type describes its widgets through `grid`. Ported from the iOS
// build's `CoreModel/WidgetGrid/GridWidget.swift`; the shared fixtures (`fixtures/widget_grid`) hold both apps to the same answers.

/** A page's widget id. Its [wire] name is what the page's stored layout keeps. */
interface GridId {
  val wire: String

  /** Its layout facts. */
  val grid: GridWidget
}

/**
 * A page's ids by their stored names: null for a name this version does not know, so that what a newer app wrote stays stored
 * where it is and is not drawn. Usually the id type's companion.
 */
fun interface GridIds<ID : GridId> {
  fun of(wire: String): ID?
}

/**
 * A closed set: a new size would touch the resizer, the size labels and the reflow. [columns] × [rows] of the 4-column grid. Extra
 * large is the Collections page's (#1425), about one phone screen of the grid (ten rows); the Filters page offers no widget at it.
 */
enum class WidgetSize(val wire: String, val columns: Int, val rows: Int) {
  Tile("tile", 1, 1),
  Strip("strip", 2, 1),
  Small("small", 2, 2),
  Row("row", 4, 1),
  Medium("medium", 4, 2),
  Large("large", 4, 4),
  ExtraLarge("xlarge", 4, 10),
  ;

  val area: Int get() = columns * rows

  /** Its name's string key: "Medium" of "Medium · 4×2". */
  val nameKey: String get() = "search_widget_size_$wire"

  /**
   * Columns × rows on a grid of [grid] columns: four, or two at large text, where Tile is 1×1, Strip and Row 2×1, Small and Medium
   * 2×2, Large 2×4, Extra large 2×10. The stored size stays what it is.
   */
  fun span(grid: Int): Pair<Int, Int> {
    if (grid >= 4) return columns to rows
    return when (this) {
      Tile -> 1 to 1
      Strip, Row -> minOf(2, grid) to 1
      Small, Medium -> minOf(2, grid) to 2
      Large -> minOf(2, grid) to 4
      ExtraLarge -> minOf(2, grid) to 10
    }
  }

  /** How far apart two sizes are for the resize handle: √(Δcolumns² + Δrows²). */
  fun distance(other: WidgetSize): Double {
    val dc = (columns - other.columns).toDouble()
    val dr = (rows - other.rows).toDouble()
    return Math.sqrt(dc * dc + dr * dr)
  }

  companion object {
    fun of(wire: String): WidgetSize? = entries.firstOrNull { it.wire == wire }
  }
}

/** A point on a page's grid, from its top start, in dp (points on iOS). */
data class GridPoint(val x: Double, val y: Double)

/**
 * What the layout needs to know of a widget: its sizes, where it goes when a stored layout has never seen it, what taking it off the
 * page does, its name and icon, and how tall it is at each size.
 */
data class GridWidget(
  /** In order of area; the resize handle steps through them in this order. */
  val sizes: List<WidgetSize>,
  val defaultSize: WidgetSize,
  val introduced: Introduced = Introduced.Shown,
  val removal: Removal = Removal.Hide,
  /** The sizes it is drawn at as a band; every other size is cells. */
  val bands: Set<WidgetSize> = emptySet(),
  /** A string key. */
  val name: String,
  /** The page's name for its symbol. */
  val icon: String,
) {
  /** Where a widget a stored layout has not seen goes. */
  enum class Introduced { Shown, Hidden }

  /** What − does: into Hidden, or its entry is deleted (a pin widget's unpin). */
  enum class Removal { Hide, Remove }

  /**
   * [Cells]: `size.rows` cells of the grid. [Band]: the grid's whole width, one row as tall as the widget measures itself, and a barrier
   * the packer never fills across.
   */
  enum class Height { Cells, Band }

  fun height(size: WidgetSize): Height = if (size in bands) Height.Band else Height.Cells

  /**
   * The size a stored one is drawn at: itself where it is offered; otherwise the nearest offered size by the resize distance, the
   * default on a tie. A size this app does not know is drawn at the default.
   */
  fun drawnSize(stored: String): WidgetSize {
    val size = WidgetSize.of(stored) ?: return defaultSize
    if (size in sizes) return size
    val nearest = sizes.minOfOrNull { size.distance(it) } ?: 0.0
    val ties = sizes.filter { Math.abs(size.distance(it) - nearest) < 1e-9 }
    return if (defaultSize in ties) defaultSize else ties.firstOrNull() ?: defaultSize
  }

  /**
   * The size a handle drag asks for. The wanted size is [start] plus the finger's movement in cells, measured from where the touch
   * began; a finger half a cell right of where it began (or half its [room] to the screen's edge, if less) and at the grid's right edge
   * counts as every column. The nearest offered size wins, [current] favoured by [bias] of a cell; on a tie, the one the finger is
   * heading for, then the smaller stored area.
   */
  fun resized(
    start: WidgetSize,
    current: WidgetSize,
    moved: GridPoint,
    pitch: GridPoint,
    grid: Int,
    nearRightEdge: Boolean,
    bias: Double,
    room: Double = Double.POSITIVE_INFINITY,
  ): WidgetSize {
    val base = start.span(grid)
    var wantedColumns = base.first + moved.x / pitch.x
    var wantedRows = base.second + moved.y / pitch.y
    if (moved.x >= minOf(pitch.x, room) / 2 && nearRightEdge) wantedColumns = grid.toDouble()
    wantedColumns = wantedColumns.coerceIn(1.0, grid.toDouble())
    // As far down as its tallest size, and never less than four rows: what a widget of the Filters page reaches.
    wantedRows = wantedRows.coerceIn(1.0, maxOf(4, sizes.maxOfOrNull { it.span(grid).second } ?: 4).toDouble())
    val out = moved.x + moved.y > 0
    fun score(size: WidgetSize): Double {
      val (c, r) = size.span(grid)
      val d = Math.sqrt((c - wantedColumns) * (c - wantedColumns) + (r - wantedRows) * (r - wantedRows))
      return d - if (size == current) bias else 0.0
    }
    fun area(size: WidgetSize) = size.span(grid).let { it.first * it.second }
    return sizes.minWithOrNull { a, b ->
      val sa = score(a)
      val sb = score(b)
      when {
        Math.abs(sa - sb) > 1e-9 -> sa.compareTo(sb)
        area(a) != area(b) -> if (out) area(b).compareTo(area(a)) else area(a).compareTo(area(b))
        // Drawn the same on two columns: the smaller.
        else -> a.area.compareTo(b.area)
      }
    } ?: current
  }
}
