package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.WidgetOption
import de.opennoodle.gallery.core.rest.search.WidgetSize
import de.opennoodle.gallery.core.rest.search.WidgetText

/**
 * What a widget on the Filters page shows of its values at a size (as the iOS build draws it in
 * `WidgetViews.swift`). Pure, so that the cut is tested without drawing.
 */
internal object WidgetValues {
  /** Generic contents: how many values each size lists. A strip shows chips, as many of these as fit. */
  fun shown(size: WidgetSize): Int = when (size) {
    WidgetSize.Tile -> 0
    WidgetSize.Strip -> 3
    WidgetSize.Small -> 4
    WidgetSize.Medium -> 6
    // Extra large is the Collections page's: no widget of this page offers it.
    WidgetSize.Large, WidgetSize.ExtraLarge -> 12
    WidgetSize.Row -> 20
  }

  /** Columns of a generic list: Small one, Medium and Large two. */
  fun columns(size: WidgetSize): Int = if (size == WidgetSize.Small) 1 else 2

  /**
   * The first [n] values in the list's own order, so that nothing moves under the finger; a chosen value they leave out takes the first
   * places. A city or a model only when it is chosen. Null while the list is on its way.
   */
  fun first(all: List<WidgetOption>?, chosen: Set<String>, n: Int): List<WidgetOption>? {
    all ?: return null
    val top = all.filter { it.parent == null }.take(n)
    val shown = top.map { it.id }.toSet()
    val missing = all.filter { it.id in chosen && it.id !in shown }
    return (missing + top.filter { it !in missing }).take(n)
  }

  /** "View all" under a Large list: there are more than it shows. */
  fun hasMore(all: List<WidgetOption>?, n: Int): Boolean = (all?.size ?: 0) > n

  /** A Row of a single choice of at most three options is segments, "All" first; anything else scrolls its chips. */
  fun isSegments(widget: SearchWidget, all: List<WidgetOption>?): Boolean =
    widget.kind == SearchWidget.Kind.Single && all != null && all.size <= 3

  /** What a tile says while it is on: its first value and how many more ("Anna +1"); a toggle its name. */
  fun short(tokens: List<WidgetText>, isToggle: Boolean, text: (WidgetText) -> String, name: String): String {
    val first = tokens.firstOrNull() ?: return name
    if (isToggle) return name
    return text(first) + if (tokens.size > 1) " +${tokens.size - 1}" else ""
  }

  // ---- People

  /** Faces: Small four without names, Medium a row of five with names, Large twelve in four columns. */
  fun faces(size: WidgetSize): Int = when (size) {
    WidgetSize.Small -> 4
    WidgetSize.Medium -> 5
    else -> 12
  }

  fun faceColumns(size: WidgetSize): Int = when (size) {
    WidgetSize.Small -> 2
    WidgetSize.Medium -> 5
    else -> 4
  }

  /** The chosen first, then the most photographed of the rest; the chosen are there before the list is. Null: nothing to show yet. */
  fun people(all: List<WidgetOption>?, chosen: List<PersonPick>, n: Int): List<WidgetOption>? {
    val picked = chosen.map { person -> all?.firstOrNull { it.id == person.filterId } ?: WidgetOption(person.filterId, WidgetText.Verbatim(person.name)) }
    if (all == null) return picked.takeIf { it.isNotEmpty() }?.take(n)
    val ids = picked.map { it.id }.toSet()
    return (picked + all.filter { it.id !in ids }).take(n)
  }

  // ---- When

  /** A year's bar: the year and its photos. */
  data class YearBar(val year: Int, val count: Int)

  /** The newest [n] years with photos, oldest at the start: Small 8, the others 14. */
  fun years(months: List<MonthCount>, size: WidgetSize): List<YearBar> {
    val n = if (size == WidgetSize.Small) 8 else 14
    return WhenChoices(months).years.take(n).reversed().map { YearBar(it.year, it.count) }
  }

  // ---- Places

  /** Small three countries; Medium six places, countries and cities, by count; Large nine with cities under their countries. */
  fun places(all: List<WidgetOption>, size: WidgetSize): List<WidgetOption> = when (size) {
    WidgetSize.Medium -> all.withIndex().sortedWith(compareByDescending<IndexedValue<WidgetOption>> { it.value.count ?: 0 }.thenBy { it.index }).map { it.value }.take(6)
    WidgetSize.Large -> all.take(9)
    else -> all.filter { it.parent == null }.take(3)
  }
}
