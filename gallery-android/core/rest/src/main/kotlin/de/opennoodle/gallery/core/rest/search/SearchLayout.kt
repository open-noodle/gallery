package de.opennoodle.gallery.core.rest.search

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull

// The Filters page's layout (Android search spec 4.3, 6.1, 11.2; iOS 6.6 "The layout model", "Kept" and "Edit mode"): an ordered
// list of (widget, size), placed by one deterministic first-fit packer, and kept as `searchLayout` in `SearchSettings`, one per
// device. It never names a widget: it reads the catalogue. Ported from the iOS build's `SearchLayout.swift` and
// `SearchLayoutEditing.swift`; the shared fixtures (`fixtures/search_layout`) hold both apps to the same answers.

/** One widget as the packer placed it, in cells of the grid. */
data class PackedWidget(val id: SearchWidgetId, val size: WidgetSize, val row: Int, val column: Int, val columns: Int, val rows: Int)

/** A point on the Filters page's grid, from its top start, in dp (points on iOS). */
data class GridPoint(val x: Double, val y: Double)

/**
 * The user's arrangement of the Filters page and the quick bar. Every edit returns a new layout, marked [isEdited] so that it is
 * written ([toStore]); one that changes nothing returns this layout as it was, so nothing is saved.
 */
data class SearchLayout(
  val widgets: List<Entry>,
  val hidden: List<String> = emptyList(),
  val quick: List<String> = emptyList(),
  /** Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New". */
  val isNew: Set<SearchWidgetId> = emptySet(),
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

  // ---- Writing

  /** The text to store: keys sorted, `/` not escaped, as iOS's `JSONEncoder` writes it with `.sortedKeys, .withoutEscapingSlashes`. */
  val text: String
    get() = buildString {
      append("{\"hidden\":").append(encoded(hidden))
      append(",\"quick\":").append(encoded(quick))
      append(",\"v\":").append(VERSION)
      append(",\"widgets\":[")
      widgets.forEachIndexed { i, e ->
        if (i > 0) append(',')
        append("{\"id\":").append(JsonPrimitive(e.id)).append(",\"size\":").append(JsonPrimitive(e.size)).append('}')
      }
      append("]}")
    }

  /** What `searchLayout` holds now: the layout once the user changed it, the text it was read from until then. */
  val toStore: String? get() = if (isEdited) text else original

  // ---- What is drawn

  /**
   * The widgets the page draws, in order, each at the size it is drawn at: known to this app, not hidden, not twice, and shown here
   * ([isShown]: neither gated by the server or the page, nor empty for the whole scope).
   */
  fun drawn(isShown: (SearchWidgetId) -> Boolean): List<WidgetEntry> {
    val hiddenIds = hidden.toSet()
    val seen = mutableSetOf<SearchWidgetId>()
    return widgets.mapNotNull { entry ->
      val id = SearchWidgetId.of(entry.id) ?: return@mapNotNull null
      if (entry.id in hiddenIds || !isShown(id) || !seen.add(id)) null else WidgetEntry(id, id.descriptor.drawnSize(entry.size))
    }
  }

  /** What Hidden lists: those this app knows and that are offered here. A gated one is not listed. */
  fun hiddenIds(isShown: (SearchWidgetId) -> Boolean): List<SearchWidgetId> =
    hidden.mapNotNull { SearchWidgetId.of(it) }.filter { isShown(it) }.distinct()

  /** The quick filters in the user's order. Ids this app does not know stay stored and are left out here. */
  val quickIds: List<SearchWidgetId> get() = quick.mapNotNull { SearchWidgetId.of(it) }

  /** The list in packed reading order. Entries not drawn keep their place after the drawn entry before them; only drawn ones move. */
  fun inPackedOrder(columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout {
    val shown = drawn(isShown)
    val order = pack(shown, columns).associate { it.id to (it.row to it.column) }
    val drawnIds = shown.map { it.id.wire }.toSet()
    val leading = mutableListOf<Entry>()
    val runs = mutableListOf<Pair<SearchWidgetId, MutableList<Entry>>>()
    val placed = mutableSetOf<String>()
    for (entry in widgets) {
      val id = SearchWidgetId.of(entry.id)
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
  private fun edited(next: SearchLayout): SearchLayout =
    if (isReadable && next.widgets == widgets && next.hidden == hidden && next.quick == quick) this else next.copy(isEdited = true)

  /**
   * The drawn widgets in [order], each at the size given there; entries not drawn keep their place after the drawn entry before them.
   * Then the list is put in packed reading order. A drop and every move end here.
   */
  fun arrange(order: List<WidgetEntry>, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout {
    val shown = drawn(isShown).map { it.id }.toSet()
    val sizes = LinkedHashMap<SearchWidgetId, WidgetSize>().apply { order.forEach { putIfAbsent(it.id, it.size) } }
    val leading = mutableListOf<Entry>()
    val runs = mutableMapOf<SearchWidgetId, MutableList<Entry>>()
    val seen = LinkedHashSet<SearchWidgetId>()
    var last: SearchWidgetId? = null
    for (entry in widgets) {
      val id = SearchWidgetId.of(entry.id)
      if (id != null && id in shown && seen.add(id)) {
        // A widget whose size the drag changed stores it; one it left alone keeps what was stored (a size no longer offered stays
        // until the user resizes).
        val drawnSize = id.descriptor.drawnSize(entry.size)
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
  fun move(id: SearchWidgetId, index: Int, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout {
    val shown = drawn(isShown)
    val from = shown.indexOfFirst { it.id == id }
    if (from < 0) return this
    return arrange(inserting(shown, from, index), columns, isShown)
  }

  fun resize(id: SearchWidgetId, size: WidgetSize, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout =
    arrange(drawn(isShown).map { if (it.id == id) WidgetEntry(id, size) else it }, columns, isShown)

  /** A tap on the handle, and TalkBack's step: the next size by area, from the largest back to the smallest. */
  fun nextSize(id: SearchWidgetId, isShown: (SearchWidgetId) -> Boolean): WidgetSize {
    val sizes = id.descriptor.sizes
    val now = drawn(isShown).firstOrNull { it.id == id }?.size
    val at = sizes.indexOf(now)
    return if (now == null || at < 0) id.descriptor.defaultSize else sizes[(at + 1) % sizes.size]
  }

  /** Off the page into Hidden. Its quick filter stays. */
  fun hide(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout {
    val next = copy(widgets = widgets.filter { it.id != id.wire }, hidden = if (id.wire in hidden) hidden else hidden + id.wire)
    return edited(next.inPackedOrder(columns, isShown))
  }

  /** Back from Hidden at its default size, at the end of the layout. */
  fun restore(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout {
    val next = copy(
      hidden = hidden.filter { it != id.wire },
      widgets = widgets.filter { it.id != id.wire } + Entry(id.wire, id.descriptor.defaultSize.wire),
    )
    return edited(next.inPackedOrder(columns, isShown))
  }

  /** The default widgets, sizes and quick filters. What a newer app stored stays, after them, for when it reads the layout again. */
  fun reset(): SearchLayout {
    fun unknown(id: String) = SearchWidgetId.of(id) == null
    val fresh = defaults
    return edited(
      copy(
        widgets = fresh.widgets + widgets.filter { unknown(it.id) },
        hidden = hidden.filter(::unknown),
        quick = fresh.quick + quick.filter(::unknown),
      ),
    )
  }

  // ---- TalkBack's moves

  fun position(id: SearchWidgetId, isShown: (SearchWidgetId) -> Boolean): Position? {
    val shown = drawn(isShown)
    val at = shown.indexOfFirst { it.id == id }
    return if (at < 0) null else Position(at + 1, shown.size)
  }

  /** To the nearest earlier index that changes the packed order, so that a move never does nothing. Null: none does. */
  fun moveEarlier(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? {
    val at = drawn(isShown).indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (0 until at).reversed(), columns, isShown)
  }

  fun moveLater(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? {
    val shown = drawn(isShown)
    val at = shown.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (at + 1 until shown.size), columns, isShown)
  }

  fun moveToStart(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? {
    val at = drawn(isShown).indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (0 until at), columns, isShown)
  }

  fun moveToEnd(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? {
    val shown = drawn(isShown)
    val at = shown.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
    return moveFirstChanging(id, (at + 1 until shown.size).reversed(), columns, isShown)
  }

  private fun moveFirstChanging(id: SearchWidgetId, indexes: Iterable<Int>, columns: Int, isShown: (SearchWidgetId) -> Boolean): SearchLayout? {
    val now = drawn(isShown).map { it.id }
    for (index in indexes) {
      val tried = move(id, index, columns, isShown)
      if (tried.drawn(isShown).map { it.id } != now) return tried
    }
    return null
  }

  // ---- Quick filters

  /** The quick filters the bar draws here, in order: at most five, stored ones the page hides left out. */
  fun quickDrawn(isShown: (SearchWidgetId) -> Boolean): List<SearchWidgetId> = quickIds.filter(isShown).distinct().take(SearchQuickBar.MOST)

  fun isQuickFull(isShown: (SearchWidgetId) -> Boolean): Boolean = quickDrawn(isShown).size >= SearchQuickBar.MOST

  /** At the end of the bar. Null when the bar is full or it is there already: the page then says why, and nothing is saved. */
  fun addQuick(id: SearchWidgetId, isShown: (SearchWidgetId) -> Boolean): SearchLayout? =
    if (id in quickIds || isQuickFull(isShown)) null else edited(copy(quick = quick + id.wire))

  fun removeQuick(id: SearchWidgetId): SearchLayout = edited(copy(quick = quick.filter { it != id.wire }))

  /** To [index] among those drawn; stored ones the page hides keep their place after the drawn one before them. */
  fun moveQuick(id: SearchWidgetId, index: Int, isShown: (SearchWidgetId) -> Boolean): SearchLayout {
    val shown = quickDrawn(isShown)
    val from = shown.indexOf(id)
    if (from < 0) return this
    val order = shown.toMutableList().apply { removeAt(from); add(index.coerceIn(0, size), id) }
    val drawnIds = shown.map { it.wire }.toSet()
    val leading = mutableListOf<String>()
    val runs = mutableMapOf<String, MutableList<String>>()
    var last: String? = null
    for (stored in quick) {
      if (stored in drawnIds && stored !in runs) {
        runs[stored] = mutableListOf(stored)
        last = stored
      } else if (last != null) {
        runs.getValue(last) += stored
      } else {
        leading += stored
      }
    }
    return edited(copy(quick = leading + order.flatMap { runs[it.wire].orEmpty() }))
  }

  companion object {
    const val VERSION = 1

    /** The first-run layout, and what Reset brings back. */
    val defaults: SearchLayout
      get() = SearchLayout(
        widgets = SearchWidget.defaultLayout.map { Entry(it.id.wire, it.size.wire) },
        quick = SearchWidget.defaultQuick.map { it.wire },
      )

    /**
     * `searchLayout` as `SearchSettings` keeps it; null while the user never arranged anything. Read as iOS's `Codable` reads it:
     * `v` must be 1 and every key there, ids and sizes strings; otherwise the defaults, marked unreadable, and the stored text kept.
     * Ids this app does not know stay where they are, undrawn; ids of [catalogue] the text has in none of its lists are placed by
     * their `introduced` rule: shown at their default size, or put in Hidden marked new. Never into the quick bar.
     */
    fun read(text: String?, catalogue: List<SearchWidget> = SearchWidget.all): SearchLayout {
      var layout = defaults
      if (text != null) {
        layout = decode(text)?.let { (widgets, hidden, quick) -> layout.copy(widgets = widgets, hidden = hidden, quick = quick) }
          ?: layout.copy(isReadable = false)
      }
      layout = layout.copy(original = text)
      val listed = (layout.widgets.map { it.id } + layout.hidden).toSet()
      for (widget in catalogue) {
        if (widget.id.wire in listed) continue
        layout = when (widget.introduced) {
          SearchWidget.Introduced.Shown -> layout.copy(widgets = layout.widgets + Entry(widget.id.wire, widget.defaultSize.wire))
          SearchWidget.Introduced.Hidden -> layout.copy(hidden = layout.hidden + widget.id.wire, isNew = layout.isNew + widget.id)
        }
      }
      return layout
    }

    private fun decode(text: String): Triple<List<Entry>, List<String>, List<String>>? {
      val root = try {
        Json.parseToJsonElement(text) as? JsonObject
      } catch (_: Exception) {
        null
      } ?: return null
      val v = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
      if (v != VERSION) return null
      val widgets = (root["widgets"] as? JsonArray)?.map { item ->
        val o = item as? JsonObject ?: return null
        Entry(o.string("id") ?: return null, o.string("size") ?: return null)
      } ?: return null
      val hidden = strings(root["hidden"]) ?: return null
      val quick = strings(root["quick"]) ?: return null
      return Triple(widgets, hidden, quick)
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun strings(element: kotlinx.serialization.json.JsonElement?): List<String>? =
      (element as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }

    private fun encoded(list: List<String>) = list.joinToString(",", "[", "]") { JsonPrimitive(it).toString() }

    /** Each widget in list order takes the first cell, in reading order, where it fits: the only source of positions. */
    fun pack(entries: List<WidgetEntry>, columns: Int = 4): List<PackedWidget> {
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
            return@map PackedWidget(entry.id, entry.size, row, column, w, h)
          }
          row++
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
      }
    }

    /** [entries] with the one at [lifted] taken out and put back at [index] among the others: the order a gap at [index] shows. */
    fun inserting(entries: List<WidgetEntry>, lifted: Int, index: Int): List<WidgetEntry> {
      val others = entries.toMutableList()
      val me = others.removeAt(lifted)
      others.add(index.coerceIn(0, others.size), me)
      return others
    }
  }
}

// ---- The grid's geometry and the gap

/** The Filters page's grid: [columns] sharing [width], cells [cell] high, [gap] between. */
data class GridGeometry(val width: Double, val columns: Int, val cell: Double, val gap: Double) {
  /** From one column, or one row, to the next. */
  val pitchX: Double get() = (width + gap) / columns
  val pitchY: Double get() = cell + gap

  fun origin(p: PackedWidget) = GridPoint(p.column * pitchX, p.row * pitchY)

  fun size(p: PackedWidget) = GridPoint(p.columns * pitchX - gap, p.rows * pitchY - gap)

  fun centre(p: PackedWidget): GridPoint {
    val o = origin(p)
    val s = size(p)
    return GridPoint(o.x + s.x / 2, o.y + s.y / 2)
  }

  /** For each index the lifted widget could be put back at among the others, where its centre would land. */
  fun landedCentres(entries: List<WidgetEntry>, lifted: Int): List<GridPoint> =
    entries.indices.map { k -> centre(SearchLayout.pack(SearchLayout.inserting(entries, lifted, k), columns)[k]) }
}

/**
 * Where the gap stands while a widget is lifted: at the index whose landed centre is nearest the lifted copy's centre, once that one is
 * [lead] nearer than the current one and has stayed nearest for [delay]. Times in any unit, the same as [delay]'s.
 */
class GapChooser(index: Int, private val lead: Double, private val delay: Double) {
  var index: Int = index
    private set
  private var pending: Int? = null
  private var since = 0.0

  /** [distances]: from the copy's centre to the landed centre at each index. True when the gap moved. */
  fun update(distances: List<Double>, now: Double): Boolean {
    if (index >= distances.size || distances.isEmpty()) return false
    val best = distances.indices.minBy { distances[it] }
    if (best == index || distances[best] + lead > distances[index]) {
      pending = null
      return false
    }
    if (pending != best) {
      pending = best
      since = now
      return false
    }
    if (now - since < delay - 1e-9) return false
    index = best
    pending = null
    return true
  }
}

object Autoscroll {
  /**
   * Speed while a finger holds a widget or a handle within [zone] of the scroll area's [top] or [bottom]: up to [most], scaled by how
   * deep it is in the zone; negative scrolls up. With Android's 60 dp and 600 dp/s that is min(600, depth × 10) dp/s.
   */
  fun speed(zone: Double, most: Double, finger: Double, top: Double, bottom: Double): Double = when {
    finger < top + zone -> -most * minOf(1.0, (top + zone - finger) / zone)
    finger > bottom - zone -> most * minOf(1.0, (finger - (bottom - zone)) / zone)
    else -> 0.0
  }
}
