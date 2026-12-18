package de.opennoodle.gallery.core.model.grid

// A page of widgets: an ordered list of (widget, size), placed by one deterministic packer, and kept by the page as text. Moved from
// the Filters page's `SearchLayout` (#1425) without changing a rule; the page's own state wraps it. Ported from the iOS build's
// `WidgetGridLayout.swift` and `WidgetGridLayoutEditing.swift`. The type is not `GridLayout`: `ui:timeline` has one.

/** One widget as the page draws it: its id and the size it is drawn at. */
data class GridEntry<ID : GridId>(val id: ID, val size: WidgetSize)

/** One widget as the packer placed it, in cells of the grid. A band spans every column of one row. */
data class PackedGridItem<ID : GridId>(
  val id: ID,
  val size: WidgetSize,
  val row: Int,
  val column: Int,
  val columns: Int,
  val rows: Int,
  val isBand: Boolean = false,
)

/** A page's own layout, which holds a grid and adds what is its own (the quick bar, pins): `ui:design`'s `GridEditor` works on it. */
interface GridHolder<ID : GridId, Self : GridHolder<ID, Self>> {
  val grid: WidgetGridLayout<ID>

  /** This layout with [grid] in place of its own; itself where [grid] is its own grid. */
  fun withGrid(grid: WidgetGridLayout<ID>): Self

  /** The page's first-run layout, keeping what a newer app stored. */
  fun reset(): Self

  /** Nothing the user arranged differs: the editor saves nothing then. */
  fun isSameArrangement(other: Self): Boolean = grid.widgets == other.grid.widgets && grid.hidden == other.grid.hidden
}

/**
 * The user's arrangement of a page's widgets. Every edit returns a new layout, marked [isEdited] so that the page writes it; one that
 * changes nothing that is stored returns this layout as it was, so nothing is saved. What `isShown` leaves out is neither drawn nor
 * moved: its entry keeps its place after the drawn entry before it.
 */
data class WidgetGridLayout<ID : GridId>(
  /** The page's ids by their stored names. */
  val ids: GridIds<ID>,
  val widgets: List<Entry>,
  val hidden: List<String> = emptyList(),
  /** Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New". */
  val isNew: Set<ID> = emptySet(),
  /** False: the stored text could not be read (damaged, or another `v`), and the first-run layout stands in for it. */
  val isReadable: Boolean = true,
  /** Changed by the user since it was read: only then is it written (an unreadable text stays until an edit). */
  val isEdited: Boolean = false,
  /** The text it was read from. */
  val original: String? = null,
) {
  /** One entry as stored: its id and size as text, so that what a newer app wrote goes back as it came. */
  data class Entry(val id: String, val size: String)

  /** Where a widget stands among those drawn, from 1: what TalkBack reads after a move ("People, position 3 of 11"). */
  data class Position(val index: Int, val count: Int)

  // ---- Reading

  /**
   * What a page's reader does once it has the stored lists (or the first-run ones, [isReadable] false when the text could not be read):
   * it keeps the text, and places each widget of [catalogue] the lists have in neither of them by its `introduced` rule. Ids this app
   * does not know stay where they are, undrawn.
   */
  fun wasRead(text: String?, isReadable: Boolean, catalogue: List<Pair<ID, GridWidget>>): WidgetGridLayout<ID> {
    var layout = copy(isReadable = isReadable, original = text)
    val listed = (widgets.map { it.id } + hidden).toSet()
    for ((id, widget) in catalogue) {
      if (id.wire in listed) continue
      layout = when (widget.introduced) {
        GridWidget.Introduced.Shown -> layout.copy(widgets = layout.widgets + Entry(id.wire, widget.defaultSize.wire))
        GridWidget.Introduced.Hidden -> layout.copy(hidden = layout.hidden + id.wire, isNew = layout.isNew + id)
      }
    }
    return layout
  }

  // ---- What is drawn

  /**
   * The widgets the page draws, in order, each at the size it is drawn at: known to this app, not hidden, not twice, and shown here
   * ([isShown]: neither gated by the server or the page, nor empty for the whole scope).
   */
  fun drawn(isShown: (ID) -> Boolean): List<GridEntry<ID>> {
    val hiddenIds = hidden.toSet()
    val seen = mutableSetOf<ID>()
    return widgets.mapNotNull { entry ->
      val id = ids.of(entry.id) ?: return@mapNotNull null
      if (entry.id in hiddenIds || !isShown(id) || !seen.add(id)) null else GridEntry(id, id.grid.drawnSize(entry.size))
    }
  }

  /** What Hidden lists: those this app knows and that are offered here. A gated one is not listed. */
  fun hiddenIds(isShown: (ID) -> Boolean): List<ID> = hidden.mapNotNull { ids.of(it) }.filter { isShown(it) }.distinct()

  /** The list in packed reading order. Entries not drawn keep their place after the drawn entry before them; only drawn ones move. */
  fun inPackedOrder(columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> {
    val shown = drawn(isShown)
    val order = pack(shown, columns).associate { it.id to (it.row to it.column) }
    val drawnIds = shown.map { it.id.wire }.toSet()
    // Each drawn entry with the undrawn ones after it; those before the first drawn entry stay first.
    val leading = mutableListOf<Entry>()
    val runs = mutableListOf<Pair<ID, MutableList<Entry>>>()
    val placed = mutableSetOf<String>()
    for (entry in widgets) {
      val id = ids.of(entry.id)
      if (entry.id in drawnIds && id != null && placed.add(entry.id)) {
        runs += id to mutableListOf(entry)
      } else if (runs.isEmpty()) {
        leading += entry
      } else {
        runs.last().second += entry
      }
    }
    val sorted = runs.sortedWith(compareBy({ order[it.first]?.first ?: 0 }, { order[it.first]?.second ?: 0 }))
    return copy(widgets = leading + sorted.flatMap { it.second })
  }

  // ---- Edits

  /** [next] as an edit: marked edited, unless it changes nothing that is stored, so that nothing is saved. */
  private fun edited(next: WidgetGridLayout<ID>): WidgetGridLayout<ID> =
    if (isReadable && next.widgets == widgets && next.hidden == hidden) this else next.copy(isEdited = true)

  /**
   * The drawn widgets in [order], each at the size given there; entries not drawn keep their place after the drawn entry before them.
   * Then the list is put in packed reading order. A drop and every move end here.
   */
  fun arrange(order: List<GridEntry<ID>>, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> {
    val shown = drawn(isShown).map { it.id }.toSet()
    val sizes = LinkedHashMap<ID, WidgetSize>().apply { order.forEach { putIfAbsent(it.id, it.size) } }
    val leading = mutableListOf<Entry>()
    val runs = mutableMapOf<ID, MutableList<Entry>>()
    val seen = LinkedHashSet<ID>()
    var last: ID? = null
    for (entry in widgets) {
      val id = ids.of(entry.id)
      if (id != null && id in shown && seen.add(id)) {
        // A widget whose size the drag changed stores it; one it left alone keeps what was stored (a size no longer offered stays
        // until the user resizes).
        val drawnSize = id.grid.drawnSize(entry.size)
        val size = sizes[id]?.let { if (it == drawnSize) entry.size else it.wire } ?: entry.size
        runs[id] = mutableListOf(Entry(entry.id, size))
        last = id
      } else if (last != null) {
        runs.getValue(last) += entry
      } else {
        leading += entry
      }
    }
    // A drawn widget [order] leaves out keeps its entry, at the end.
    val ordered = order.map { it.id }.toSet()
    val next = copy(widgets = leading + order.flatMap { runs[it.id].orEmpty() } + (seen - ordered).flatMap { runs[it].orEmpty() })
    return edited(next.inPackedOrder(columns, isShown))
  }

  /** Moves a drawn widget to [index] among the drawn ones. */
  fun move(id: ID, index: Int, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> {
    val shown = drawn(isShown)
    val from = shown.indexOfFirst { it.id == id }
    if (from < 0) return this
    return arrange(inserting(shown, from, index), columns, isShown)
  }

  fun resize(id: ID, size: WidgetSize, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> =
    arrange(drawn(isShown).map { if (it.id == id) GridEntry(id, size) else it }, columns, isShown)

  /** A tap on the handle, and TalkBack's step: the next size by area, from the largest back to the smallest. */
  fun nextSize(id: ID, isShown: (ID) -> Boolean): WidgetSize {
    val sizes = id.grid.sizes
    val now = drawn(isShown).firstOrNull { it.id == id }?.size
    val at = sizes.indexOf(now)
    return if (now == null || at < 0) id.grid.defaultSize else sizes[(at + 1) % sizes.size]
  }

  /** Off the page into Hidden. What followed it, undrawn, follows the drawn entry before it. */
  fun hide(id: ID, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> {
    val next = copy(widgets = widgets.filter { it.id != id.wire }, hidden = if (id.wire in hidden) hidden else hidden + id.wire)
    return edited(next.inPackedOrder(columns, isShown))
  }

  /** Back from Hidden at its default size, at the end of the layout. */
  fun restore(id: ID, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> {
    val next = copy(
      hidden = hidden.filter { it != id.wire },
      widgets = widgets.filter { it.id != id.wire } + Entry(id.wire, id.grid.defaultSize.wire),
    )
    return edited(next.inPackedOrder(columns, isShown))
  }

  /**
   * Onto the page at [index] among the drawn ones, at [size]: out of Hidden, or from where it was drawn. Past the last, at the end. What
   * followed the drawn entry before [index], undrawn, stays with it.
   */
  fun insert(id: ID, size: WidgetSize, index: Int, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> {
    val base = copy(hidden = hidden.filter { it != id.wire }, widgets = widgets.filter { it.id != id.wire })
    val shown = base.drawn(isShown)
    val entry = Entry(id.wire, size.wire)
    val at = if (index < shown.size) base.widgets.indexOfFirst { it.id == shown[maxOf(0, index)].id.wire } else -1
    val next = base.copy(widgets = if (at >= 0) base.widgets.toMutableList().apply { add(at, entry) } else base.widgets + entry)
    return edited(next.inPackedOrder(columns, isShown))
  }

  /** Off the page for good: its entry is deleted, and it is not put in Hidden ([GridWidget.Removal.Remove]). */
  fun remove(id: ID, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID> {
    val next = copy(widgets = widgets.filter { it.id != id.wire }, hidden = hidden.filter { it != id.wire })
    return edited(next.inPackedOrder(columns, isShown))
  }

  /**
   * The [defaults]' widgets and Hidden ([defaultsHidden]: a widget introduced hidden starts there). What a newer app stored stays, after
   * them, for when that app reads the layout again.
   */
  fun reset(defaults: List<Entry>, defaultsHidden: List<String> = emptyList()): WidgetGridLayout<ID> {
    fun unknown(id: String) = ids.of(id) == null
    return edited(copy(widgets = defaults + widgets.filter { unknown(it.id) }, hidden = defaultsHidden + hidden.filter(::unknown)))
  }

  // ---- TalkBack's moves

  fun position(id: ID, isShown: (ID) -> Boolean): Position? {
    val shown = drawn(isShown)
    val at = shown.indexOfFirst { it.id == id }
    return if (at < 0) null else Position(at + 1, shown.size)
  }

  /** To the nearest earlier index that changes the packed order, so that a move never does nothing. Null: none does. */
  fun moveEarlier(id: ID, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID>? {
    val at = drawn(isShown).indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (0 until at).reversed(), columns, isShown)
  }

  fun moveLater(id: ID, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID>? {
    val shown = drawn(isShown)
    val at = shown.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (at + 1 until shown.size), columns, isShown)
  }

  fun moveToStart(id: ID, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID>? {
    val at = drawn(isShown).indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (0 until at), columns, isShown)
  }

  fun moveToEnd(id: ID, columns: Int = 4, isShown: (ID) -> Boolean): WidgetGridLayout<ID>? {
    val shown = drawn(isShown)
    val at = shown.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (at + 1 until shown.size).reversed(), columns, isShown)
  }

  private fun moveFirstChanging(id: ID, indexes: Iterable<Int>, columns: Int, isShown: (ID) -> Boolean): WidgetGridLayout<ID>? {
    val now = drawn(isShown).map { it.id }
    for (index in indexes) {
      val tried = move(id, index, columns, isShown)
      if (tried.drawn(isShown).map { it.id } != now) return tried
    }
    return null
  }

  companion object {
    /**
     * Bands split the list into runs of cells. Each widget of a run, in list order, takes the first cell, in reading order, below the
     * band before the run, where it fits; nothing moves back to fill a hole beyond that rule, and nothing after a band fills a hole
     * before it. A band takes the whole width of the row after the run before it. Without bands the whole list is one run. The only
     * source of positions.
     */
    fun <ID : GridId> pack(entries: List<GridEntry<ID>>, columns: Int = 4): List<PackedGridItem<ID>> {
      val out = mutableListOf<PackedGridItem<ID>>()
      val run = mutableListOf<GridEntry<ID>>()
      var top = 0
      fun flush() {
        if (run.isEmpty()) return
        val packed = firstFit(run, columns)
        out += if (top == 0) packed else packed.map { it.copy(row = it.row + top) }
        top += packed.maxOfOrNull { it.row + it.rows } ?: 0
        run.clear()
      }
      for (entry in entries) {
        if (entry.id.grid.height(entry.size) == GridWidget.Height.Band) {
          flush()
          out += PackedGridItem(entry.id, entry.size, top, 0, columns, 1, isBand = true)
          top += 1
        } else {
          run += entry
        }
      }
      flush()
      return out
    }

    /** Each widget in list order takes the first cell, in reading order, where it fits. */
    private fun <ID : GridId> firstFit(entries: List<GridEntry<ID>>, columns: Int): List<PackedGridItem<ID>> {
      val taken = mutableListOf<BooleanArray>()
      fun isFree(row: Int, column: Int, w: Int, h: Int): Boolean {
        for (r in row until row + h) {
          if (r >= taken.size) continue
          for (c in column until column + w) if (taken[r][c]) return false
        }
        return true
      }
      return entries.map { entry ->
        val (w, h) = entry.size.span(columns)
        var row = 0
        while (true) {
          val column = (0..columns - w).firstOrNull { isFree(row, it, w, h) }
          if (column != null) {
            while (taken.size < row + h) taken += BooleanArray(columns)
            for (r in row until row + h) for (c in column until column + w) taken[r][c] = true
            return@map PackedGridItem(entry.id, entry.size, row, column, w, h)
          }
          row++
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
      }
    }

    /** [entries] with the one at [lifted] taken out and put back at [index] among the others: the order a gap at [index] shows. */
    fun <ID : GridId> inserting(entries: List<GridEntry<ID>>, lifted: Int, index: Int): List<GridEntry<ID>> {
      val others = entries.toMutableList()
      val me = others.removeAt(lifted)
      others.add(index.coerceIn(0, others.size), me)
      return others
    }
  }
}
