package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.grid.GridEntry
import de.opennoodle.gallery.core.model.grid.GridHolder
import de.opennoodle.gallery.core.model.grid.PackedGridItem
import de.opennoodle.gallery.core.model.grid.WidgetGridLayout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull

// The Filters page's layout (as iOS keeps it): the widget grid's engine (`core:model`'s `grid`, #1425) over the search widgets, and the
// quick bar, kept as `searchLayout` in `SearchSettings`, one per device. It never names a widget: it reads the catalogue. Ported from the
// iOS build's `SearchLayout.swift`; the shared fixtures (`fixtures/search_layout`) hold both apps to the same answers.

/** One widget as the packer placed it, in cells of the grid. */
typealias PackedWidget = PackedGridItem<SearchWidgetId>

/** A widget and the size it stands at. */
typealias WidgetEntry = GridEntry<SearchWidgetId>

typealias GridPoint = de.opennoodle.gallery.core.model.grid.GridPoint
typealias GridGeometry = de.opennoodle.gallery.core.model.grid.GridGeometry
typealias GapChooser = de.opennoodle.gallery.core.model.grid.GapChooser
typealias Autoscroll = de.opennoodle.gallery.core.model.grid.Autoscroll
typealias WidgetSize = de.opennoodle.gallery.core.model.grid.WidgetSize

/**
 * The user's arrangement of the Filters page ([grid]) and the quick bar ([quick]). Every edit returns a new layout, marked [isEdited] so
 * that it is written ([toStore]); one that changes nothing returns this layout as it was, so nothing is saved. The grid's rules are the
 * engine's; this adds the quick bar, reading and writing.
 */
class SearchLayout(override val grid: WidgetGridLayout<SearchWidgetId>, val quick: List<String> = emptyList()) : GridHolder<SearchWidgetId, SearchLayout> {
  constructor(
    widgets: List<Entry>,
    hidden: List<String> = emptyList(),
    quick: List<String> = emptyList(),
    isNew: Set<SearchWidgetId> = emptySet(),
    isReadable: Boolean = true,
    isEdited: Boolean = false,
    original: String? = null,
  ) : this(WidgetGridLayout(SearchWidgetId, widgets, hidden, isNew, isReadable, isEdited, original), quick)

  /** One entry as stored: its id and size as text, so that what a newer app wrote goes back as it came. */
  typealias Entry = WidgetGridLayout.Entry

  /** Where a widget stands among those drawn, from 1: what TalkBack reads after a move ("People, position 3 of 11"). */
  typealias Position = WidgetGridLayout.Position

  val widgets: List<Entry> get() = grid.widgets
  val hidden: List<String> get() = grid.hidden

  /** Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New". */
  val isNew: Set<SearchWidgetId> get() = grid.isNew

  /** False: the stored text could not be read (damaged, or another `v`), and the first-run layout stands in for it. */
  val isReadable: Boolean get() = grid.isReadable

  /** Changed by the user since it was read: only then is it written (an unreadable text stays until an edit). */
  val isEdited: Boolean get() = grid.isEdited

  /** The text it was read from. */
  val original: String? get() = grid.original

  fun copy(
    widgets: List<Entry> = this.widgets,
    hidden: List<String> = this.hidden,
    quick: List<String> = this.quick,
    isNew: Set<SearchWidgetId> = this.isNew,
    isReadable: Boolean = this.isReadable,
    isEdited: Boolean = this.isEdited,
    original: String? = this.original,
  ): SearchLayout = SearchLayout(grid.copy(widgets = widgets, hidden = hidden, isNew = isNew, isReadable = isReadable, isEdited = isEdited, original = original), quick)

  override fun equals(other: Any?): Boolean = other is SearchLayout && other.grid == grid && other.quick == quick

  override fun hashCode(): Int = 31 * grid.hashCode() + quick.hashCode()

  override fun toString(): String = "SearchLayout(grid=$grid, quick=$quick)"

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

  // ---- The grid, forwarded

  fun drawn(isShown: (SearchWidgetId) -> Boolean): List<WidgetEntry> = grid.drawn(isShown)

  fun hiddenIds(isShown: (SearchWidgetId) -> Boolean): List<SearchWidgetId> = grid.hiddenIds(isShown)

  /** The quick filters in the user's order. Ids this app does not know stay stored and are left out here. */
  val quickIds: List<SearchWidgetId> get() = quick.mapNotNull { SearchWidgetId.of(it) }

  fun inPackedOrder(columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout = with(grid.inPackedOrder(columns, isShown))

  fun arrange(order: List<WidgetEntry>, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout = with(grid.arrange(order, columns, isShown))

  fun move(id: SearchWidgetId, index: Int, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout = with(grid.move(id, index, columns, isShown))

  fun resize(id: SearchWidgetId, size: WidgetSize, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout =
    with(grid.resize(id, size, columns, isShown))

  /** A tap on the handle, and TalkBack's step: the next size by area, from the largest back to the smallest. */
  fun nextSize(id: SearchWidgetId, isShown: (SearchWidgetId) -> Boolean): WidgetSize = grid.nextSize(id, isShown)

  /** Off the page into Hidden. Its quick filter stays. */
  fun hide(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout = with(grid.hide(id, columns, isShown))

  /** Back from Hidden at its default size, at the end of the layout. */
  fun restore(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout = with(grid.restore(id, columns, isShown))

  /** The default widgets, sizes and quick filters. What a newer app stored stays, after them, for when it reads the layout again. */
  override fun reset(): SearchLayout {
    val fresh = defaults
    return edited(SearchLayout(grid.reset(fresh.widgets, fresh.grid.hidden), fresh.quick + quick.filter { SearchWidgetId.of(it) == null }))
  }

  fun position(id: SearchWidgetId, isShown: (SearchWidgetId) -> Boolean): Position? = grid.position(id, isShown)

  /** To the nearest earlier index that changes the packed order, so that a move never does nothing. Null: none does. */
  fun moveEarlier(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? = grid.moveEarlier(id, columns, isShown)?.let(::with)

  fun moveLater(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? = grid.moveLater(id, columns, isShown)?.let(::with)

  fun moveToStart(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? = grid.moveToStart(id, columns, isShown)?.let(::with)

  fun moveToEnd(id: SearchWidgetId, columns: Int = 4, isShown: (SearchWidgetId) -> Boolean): SearchLayout? = grid.moveToEnd(id, columns, isShown)?.let(::with)

  /** This layout with the grid an edit of it answered: the same layout where the grid did not change. */
  private fun with(next: WidgetGridLayout<SearchWidgetId>): SearchLayout = withGrid(next)

  override fun withGrid(grid: WidgetGridLayout<SearchWidgetId>): SearchLayout = if (grid === this.grid) this else SearchLayout(grid, quick)

  /** The quick bar is arranged too: a change of it alone is saved. */
  override fun isSameArrangement(other: SearchLayout): Boolean = widgets == other.widgets && hidden == other.hidden && quick == other.quick

  /** [next] as an edit: marked edited, unless it changes nothing that is stored, so that nothing is saved. */
  private fun edited(next: SearchLayout): SearchLayout =
    if (isReadable && next.widgets == widgets && next.hidden == hidden && next.quick == quick) this else next.copy(isEdited = true)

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
      val fresh = defaults
      val decoded = text?.let(::decode)
      val layout = decoded?.let { (widgets, hidden, quick) -> SearchLayout(widgets, hidden, quick) } ?: fresh
      val grid = layout.grid.wasRead(text, isReadable = text == null || decoded != null, catalogue.map { it.id to it.grid })
      return SearchLayout(grid, layout.quick)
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
    fun pack(entries: List<WidgetEntry>, columns: Int = 4): List<PackedWidget> = WidgetGridLayout.pack(entries, columns)

    /** [entries] with the one at [lifted] taken out and put back at [index] among the others: the order a gap at [index] shows. */
    fun inserting(entries: List<WidgetEntry>, lifted: Int, index: Int): List<WidgetEntry> = WidgetGridLayout.inserting(entries, lifted, index)
  }
}
