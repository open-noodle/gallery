// What the filter lists left once the widget catalogue (`SearchWidgets.swift`, search spec 6.15) took their place: the
// camera's label, availability's three states and the pickers' sorts.

extension SearchFilters {
  public var cameraLabel: String { camera?.model ?? camera?.make ?? "" }
}

/// Whether a widget shows on a page: hidden, greyed (#910), or there to use.
public enum SearchSectionState: Sendable { case available, greyed, hidden }

/// The pickers' sorts (6.5). Folding and hiding by hand became the Filters page's sizes and its Hidden list (6.6), so only
/// the sorts are left. Names a later version no longer has are their defaults.
public struct SearchSheetPrefs: Hashable, Sendable {
  public enum ListSort: String, CaseIterable, Sendable { case count, name }
  public enum PeopleType: String, CaseIterable, Sendable { case all, people, pets }

  public var peopleSort: ListSort
  public var placesSort: ListSort
  public var peopleType: PeopleType

  /// From what was stored; anything unknown or missing is its default.
  public init(peopleSort: String? = nil, placesSort: String? = nil, peopleType: String? = nil) {
    self.peopleSort = peopleSort.flatMap(ListSort.init) ?? .count
    self.placesSort = placesSort.flatMap(ListSort.init) ?? .count
    self.peopleType = peopleType.flatMap(PeopleType.init) ?? .all
  }
}

extension SearchState {
  /// File name and description have no place in a smart search, so their fields cannot be edited during one.
  public var canEditFileNameAndDescription: Bool { !isQueryMode }

  /// Several tags: any of them when browsing, all of them in a smart search.
  public var tagsMatchAll: Bool { isQueryMode }
}
