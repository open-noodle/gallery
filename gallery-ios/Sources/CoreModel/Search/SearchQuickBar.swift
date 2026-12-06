// The quick filter bar (search spec 6.4): the Filters button, then up to five of the user's quick filters, icons only. It
// iterates the catalogue and never names a widget (6.15).

public struct SearchQuickBar: Hashable, Sendable {
  /// Drawn entries at most; stored ones the page or the server hides do not count.
  public static let most = 5

  /// What the bar draws, in the user's order: each shown, active or greyed (#910).
  public let filters: [SearchWidgetState]
  /// Filters on that the bar does not show: the Filters button's badge. Neither the text query nor what the page fixes.
  public let elsewhere: Int

  /// `stored` is the user's arrangement (`searchLayout`'s quick list), or `SearchWidget.defaultQuick`.
  public init(
    _ stored: [SearchWidgetID], state: SearchState, scope: SearchScope, server: SearchServer, options: SearchOptions,
    wholeScope: SearchAvailability?
  ) {
    var seen = Set<SearchWidgetID>()
    let unique = stored.filter { seen.insert($0).inserted }
    filters = Array(state.widgets(unique, in: scope, on: server, options: options, wholeScope: wholeScope).prefix(Self.most))
    let drawn = Set(filters.map(\.id))
    elsewhere = state.activeWidgets(in: scope).filter { !drawn.contains($0) }.count
  }
}

extension SearchWidget {
  /// A toggle's tap: on, or off again (6.4).
  public func flip(_ filters: inout SearchFilters) {
    guard kind == .toggle, let option = listing(SearchOptions())?.first else { return }
    selecting(option, &filters)
  }
}
