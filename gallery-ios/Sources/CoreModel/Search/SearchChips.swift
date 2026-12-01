// The chip row, the filter sections and the total: what shows, and whether it can be touched (21.2, 21.4).

public enum SearchMainChip: String, CaseIterable, Sendable {
  case people, when, places, tags

  var section: SearchSection {
    switch self {
    case .people: .people
    case .when: .when
    case .places: .places
    case .tags: .tags
    }
  }

  func has(_ a: SearchAvailability) -> Bool { section.has(a, wholeScope: true) }
}

/// Filters with a chip of their own and a button to remove it.
public enum SearchExtraFilter: String, CaseIterable, Sendable {
  case favorites, mediaType, rating, camera, album, text, dateRange, archived, untagged
}

/// A chip of the row. A hidden one is not in the row at all.
public struct SearchChip: Hashable, Sendable {
  public let chip: SearchMainChip
  public let isActive: Bool
  /// False is greyed: nothing to choose, because of the other filters.
  public let isEnabled: Bool
}

extension SearchState {
  /// Those that are on and that this screen does not fix.
  public func extras(in scope: SearchScope) -> [SearchExtraFilter] {
    SearchExtraFilter.allCases.filter { extra in
      switch extra {
      case .favorites: filters.favoritesOnly && scope.leavesOpen(.favorites)
      case .mediaType: filters.mediaType != .all && scope.leavesOpen(.mediaType)
      case .rating: filters.minRating != nil
      case .camera: filters.camera != nil
      case .album: filters.album != .any && scope.leavesOpen(.albums)
      case .text: !filters.text.isEmpty
      case .dateRange: filters.date?.isCustom == true
      case .archived: filters.archivedOnly && scope.leavesOpen(.archived)
      case .untagged: filters.untagged
      }
    }
  }

  public mutating func clear(_ extra: SearchExtraFilter) {
    switch extra {
    case .favorites: filters.favoritesOnly = false
    case .mediaType: filters.mediaType = .all
    case .rating: filters.minRating = nil
    case .camera: filters.camera = nil
    case .album: filters.album = .any
    case .text: filters.text = SearchText()
    case .dateRange: filters.date = nil
    case .archived: filters.archivedOnly = false
    case .untagged: filters.setUntagged(false)
    }
  }

  /// How many filters are on, the query included. Clear all shows from two. A screen's own person does not count.
  public func activeFilterCount(in scope: SearchScope) -> Int {
    let main = [
      !filters.people.isEmpty, filters.date.map { !$0.isCustom } ?? false, filters.place != nil && scope.leavesOpen(.places),
      !filters.tags.isEmpty, isQueryMode,
    ]
    return main.count { $0 } + extras(in: scope).count
  }

  public func offersClearAll(in scope: SearchScope) -> Bool { activeFilterCount(in: scope) >= 2 }

  /// People first names, as the chip shows them; a person page's own person leads.
  public func chipPeople(fixed: SearchPerson?) -> [SearchPerson] {
    [fixed].compactMap { $0 } + filters.people.filter { $0.filterId != fixed?.filterId }
  }

  /// Hidden when the screen fixes it, or when the whole scope has none of it; greyed when only the other filters leave none.
  /// One that is on always shows, so it can be changed or cleared.
  public func chips(
    in scope: SearchScope, options: SearchOptions, wholeScope: SearchAvailability?, fixed: SearchPerson? = nil
  ) -> [SearchChip] {
    guard options.facetsSupported else { return [] }
    return SearchMainChip.allCases.compactMap { chip in
      let isActive = switch chip {
      case .people: !chipPeople(fixed: fixed).isEmpty
      case .when: filters.date.map { !$0.isCustom } ?? false
      case .places: filters.place != nil
      case .tags: !filters.tags.isEmpty
      }
      guard scope.leavesOpen(chip.section), isActive || wholeScope.map(chip.has) ?? true else { return nil }
      // A date range is a When filter too: When stays tappable to replace it, even when the range leaves nothing.
      let isPossible = isActive || (chip == .when && filters.date != nil) || options.availability.map(chip.has) ?? true
      return SearchChip(chip: chip, isActive: isActive, isEnabled: isPossible)
    }
  }
}

extension SearchPerson {
  /// The first word of the name.
  public var firstName: String {
    dartTrim(name).split { $0.unicodeScalars.allSatisfy(\.properties.isWhitespace) }.first.map(String.init) ?? ""
  }
}

extension SearchFilters {
  /// `#beach #food`
  public var tagsLabel: String { tags.map { "#\($0.value)" }.joined(separator: " ") }
  /// “menu” “dinner”
  public var textLabel: String { text.values.map { "“\($0)”" }.joined(separator: " ") }
  public var cameraLabel: String { camera?.model ?? camera?.make ?? "" }
}

extension SearchSection {
  /// Whether there is anything to choose. Photo or video needs both kinds in the scope, but under filters only something at
  /// all: photos alone still leave videos a live choice. Untagged goes only with the scope's last tag.
  func has(_ a: SearchAvailability, wholeScope: Bool) -> Bool {
    switch self {
    case .favorites: a.hasFavorites
    case .mediaType: wholeScope ? a.hasImages && a.hasVideos : a.hasImages || a.hasVideos
    case .rating: a.hasRatings
    case .camera: a.hasCameras
    case .albums: a.hasAssetsInAlbum && a.hasAssetsNotInAlbum
    case .untagged: !wholeScope || a.hasTags
    case .people: a.hasPeople
    case .when: a.hasAssets
    case .places: a.hasPlaces
    case .tags: a.hasTags
    case .text, .archived: true
    }
  }
}

public enum SearchSectionState: Sendable { case available, greyed, hidden }

extension SearchFilters {
  func isActive(_ section: SearchSection) -> Bool {
    switch section {
    case .favorites: favoritesOnly
    case .mediaType: mediaType != .all
    case .rating: minRating != nil
    case .camera: camera != nil
    case .albums: album != .any
    case .text: !text.isEmpty
    case .archived: archivedOnly
    case .untagged: untagged
    case .people: !people.isEmpty
    case .when: date != nil
    case .places: place != nil
    case .tags: !tags.isEmpty
    }
  }

  /// Never per option: whenever stars show, all five do.
  public func state(
    of section: SearchSection, in scope: SearchScope, wholeScope: SearchAvailability?, current: SearchAvailability?
  ) -> SearchSectionState {
    if !scope.leavesOpen(section) { return .hidden }
    if isActive(section) { return .available }
    if let wholeScope, !section.has(wholeScope, wholeScope: true) { return .hidden }
    if let current, !section.has(current, wholeScope: false) { return .greyed }
    return .available
  }
}

/// The sections of the filter sheet, in its order. Names are what the setting stores.
public enum SearchSheetSection: String, CaseIterable, Sendable {
  case favorites, mediaType, rating, camera, albums, text, dateRange, archived, untagged

  /// A switch has no heading to fold under.
  public var canCollapse: Bool {
    switch self {
    case .favorites, .archived, .untagged: false
    case .mediaType, .rating, .camera, .albums, .text, .dateRange: true
    }
  }

  /// A date range has no list that could be empty.
  var section: SearchSection? { SearchSection(rawValue: rawValue) }

  func isActive(_ filters: SearchFilters) -> Bool {
    section.map(filters.isActive) ?? filters.date?.isCustom ?? false
  }
}

/// Sections folded or hidden by hand (21.4), and the sheets' sorts. Names a later version no longer has are kept, not used.
public struct SearchSheetPrefs: Hashable, Sendable {
  public enum ListSort: String, CaseIterable, Sendable { case count, name }
  public enum PeopleType: String, CaseIterable, Sendable { case all, people, pets }

  public private(set) var collapsed: Set<String>
  public private(set) var hidden: Set<String>
  public var peopleSort: ListSort
  public var placesSort: ListSort
  public var peopleType: PeopleType

  /// From what was stored; anything unknown or missing is its default.
  public init(
    collapsed: String? = nil, hidden: String? = nil, peopleSort: String? = nil, placesSort: String? = nil,
    peopleType: String? = nil
  ) {
    func names(_ text: String?) -> Set<String> { Set((text ?? "").split(separator: ",").map(String.init)) }
    self.collapsed = names(collapsed)
    self.hidden = names(hidden)
    self.peopleSort = peopleSort.flatMap(ListSort.init) ?? .count
    self.placesSort = placesSort.flatMap(ListSort.init) ?? .count
    self.peopleType = peopleType.flatMap(PeopleType.init) ?? .all
  }

  public var collapsedText: String { collapsed.sorted { utf16Order($0, $1) < 0 }.joined(separator: ",") }
  public var hiddenText: String { hidden.sorted { utf16Order($0, $1) < 0 }.joined(separator: ",") }

  public mutating func toggleCollapsed(_ section: SearchSheetSection) { collapsed.formSymmetricDifference([section.rawValue]) }
  public mutating func toggleHidden(_ section: SearchSheetSection) { hidden.formSymmetricDifference([section.rawValue]) }
}

public struct SearchSheetRow: Hashable, Sendable {
  public let section: SearchSheetSection
  public let isActive: Bool
  public let isGreyed: Bool
  public let isCollapsed: Bool
}

/// The filter sheet: its rows, and the sections its Manage list offers.
public struct SearchSheet: Hashable, Sendable {
  public let rows: [SearchSheetRow]
  public let manageable: [SearchSheetSection]

  public init(
    _ state: SearchState, in scope: SearchScope, wholeScope: SearchAvailability?, current: SearchAvailability?,
    prefs: SearchSheetPrefs
  ) {
    let offered = SearchSheetSection.allCases.compactMap { row -> SearchSheetRow? in
      let shown =
        row.section.map { state.filters.state(of: $0, in: scope, wholeScope: wholeScope, current: current) } ?? .available
      guard shown != .hidden else { return nil }
      return SearchSheetRow(
        section: row, isActive: row.isActive(state.filters), isGreyed: shown == .greyed,
        isCollapsed: row.canCollapse && prefs.collapsed.contains(row.rawValue)
      )
    }
    manageable = offered.map(\.section)
    // One hidden by choice still shows while its filter is on, which has to stay in reach.
    rows = offered.filter { $0.isActive || !prefs.hidden.contains($0.section.rawValue) }
  }
}

extension SearchState {
  /// File name and description have no place in a smart search, so their fields cannot be edited during one.
  public var canEditFileNameAndDescription: Bool { !isQueryMode }

  /// Several tags: any of them when browsing, all of them in a smart search.
  public var tagsMatchAll: Bool { isQueryMode }
}

/// Line above the results.
public enum SearchTotal: Hashable, Sendable {
  /// The grid still shows the previous answer, whose total would be wrong.
  case searching
  case unknown
  case all(Int)
  case matches(Int)

  public init(_ state: SearchState, isPending: Bool, results: Int?, options: Int?) {
    if isPending { self = .searching } else if let total = results ?? options {
      self = state.isEmpty ? .all(total) : .matches(total)
    } else { self = .unknown }
  }
}
