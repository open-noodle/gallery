package de.opennoodle.gallery.core.rest.search

/**
 * The quick filter bar (iOS 6.4, Android search spec 4.1): the Filters button, then up to five of the user's quick filters, icons only.
 * It iterates the catalogue and never names a widget. [stored] is `searchLayout`'s quick list, or [SearchWidget.defaultQuick].
 */
class SearchQuickBar(
  stored: List<SearchWidgetId>,
  state: SearchState,
  scope: SearchScope,
  capabilities: SearchCapabilities,
  options: Options,
  wholeScope: SearchAvailability?,
) {
  /** What the bar draws, in the user's order: each shown, active or greyed (#910). */
  val filters: List<SearchWidgetState> = state.widgets(stored.distinct(), scope, capabilities, options, wholeScope).take(MOST)

  /** Filters on that the bar does not show: the Filters button's badge. Neither the text query nor what the page fixes. */
  val elsewhere: Int = filters.map { it.id }.toSet().let { drawn -> state.activeWidgets(scope).count { it !in drawn } }

  companion object {
    /** Drawn entries at most; stored ones the page or the server hides do not count. */
    const val MOST = 5
  }
}
