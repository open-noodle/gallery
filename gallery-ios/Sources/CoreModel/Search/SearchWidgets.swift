// The widget catalogue: every filter is one `SearchWidget`, and everything that shows filters (the quick
// bar, the Filters page, edit mode, the field's tokens, the Filters button's badge, "nothing matches", typing's Filters
// section, `searchLayout`) iterates `SearchWidgetID.allCases.map(\.descriptor)` and never names a widget.
//
// The split: what a widget is and its rules live here, where `swift test` runs them. What it looks like lives in
// `FeatureSearch` (`SearchWidgetViews`): views registered per id, and a generic view per size for every size a descriptor
// does not declare in `content`. A widget is still one descriptor plus its views.
//
// Adding a widget touches exactly five things: a `SearchFilters` field (decoded with a default when missing), its
// `SearchParams` mapping, its `SearchOptions`/`SearchAvailability` dimension if it has counts, the descriptor below and any
// custom views, and its strings in English and the nine locales.

/// The names `searchLayout` stores. Its only exhaustive switch is `descriptor`; the order is the first-run layout.
public enum SearchWidgetID: String, CaseIterable, Codable, Sendable {
  case people, when, places, favorites, mediaType, archived, rating, tags, camera, text, albums, untagged, unidentifiedPeople

  public var descriptor: SearchWidget {
    switch self {
    case .people: .people
    case .when: .when
    case .places: .places
    case .favorites: .favorites
    case .mediaType: .mediaType
    case .archived: .archived
    case .rating: .rating
    case .tags: .tags
    case .camera: .camera
    case .text: .text
    case .albums: .albums
    case .untagged: .untagged
    case .unidentifiedPeople: .unidentifiedPeople
    }
  }
}

/// A closed set: a new size would touch the resizer, the size labels and the reflow.
public enum WidgetSize: String, CaseIterable, Codable, Sendable {
  case tile, strip, small, row, medium, large

  /// Of the 4-column grid.
  public var columns: Int {
    switch self {
    case .tile: 1
    case .strip, .small: 2
    case .row, .medium, .large: 4
    }
  }

  public var rows: Int {
    switch self {
    case .tile, .strip, .row: 1
    case .small, .medium: 2
    case .large: 4
    }
  }

  public var area: Int { columns * rows }
}

/// What a widget, an option or a token says, for the screen to put in words. The model has no strings.
public enum WidgetText: Hashable, Sendable {
  /// A name from the library, shown as it is.
  case verbatim(String)
  /// A string key of `i18n`.
  case key(String)
  /// At least this many stars.
  case stars(Int)
  case date(SearchDate)
}

/// One choice of a list widget.
public struct WidgetOption: Hashable, Sendable {
  public let id: String
  public let label: WidgetText
  /// Nil from a server that does not count.
  public let count: Int?
  /// A face to draw in place of a symbol.
  public let face: PersonProfile?
  /// One of search's symbols, where the option has its own: a pet's paw, a video.
  public let symbol: String?
  /// The option it is part of, by its id: a city's country, a model's make. Drawn under it, and found by both names.
  public let parent: String?

  public init(
    id: String, label: WidgetText, count: Int? = nil, face: PersonProfile? = nil, symbol: String? = nil, parent: String? = nil
  ) {
    self.id = id
    self.label = label
    self.count = count
    self.face = face
    self.symbol = symbol
    self.parent = parent
  }

  /// A verbatim label as it reads.
  var name: String { if case let .verbatim(name) = label { name } else { "" } }
}

/// One active value in the field: removable on its own.
public struct FieldToken: Hashable, Sendable {
  public let widget: SearchWidgetID
  /// Which value of the widget: a person's filter id, a tag's id, a text's input.
  public let id: String
  public let text: WidgetText
  public let face: PersonProfile?

  public init(_ widget: SearchWidgetID, id: String, text: WidgetText, face: PersonProfile? = nil) {
    self.widget = widget
    self.id = id
    self.text = text
    self.face = face
  }
}

/// One filter: its identity, how it binds to `SearchFilters`, its sizes and where it shows.
public struct SearchWidget: Sendable {
  public enum Kind: Sendable { case toggle, single, multi, text, range }

  /// Where a list widget's options come from: the server's lists grow with the library, a fixed enumeration does not.
  public enum Options: Sendable { case none, fixed, server }

  /// Where a widget this app has not seen in `searchLayout` goes.
  public enum Introduced: Sendable { case shown, hidden }

  /// Sizes with a view of the widget's own; every other size draws the generic content.
  public enum Content: Hashable, Sendable {
    case generic
    case custom(Set<WidgetSize>)

    public func isCustom(_ size: WidgetSize) -> Bool { if case let .custom(sizes) = self { sizes.contains(size) } else { false } }
  }

  public let id: SearchWidgetID
  /// String keys.
  public let name: String
  public let shortName: String
  /// An SF Symbol of search's list.
  public let icon: String
  public let kind: Kind
  /// Its key in a scope's `fixedSections`.
  public let section: SearchSection
  /// The `SearchFilters` properties it reads and clears, by name. The catalogue test checks every one is someone's.
  public let binds: Set<String>
  /// In order of area; the resize handle steps through them in this order.
  public let sizes: [WidgetSize]
  public let defaultSize: WidgetSize
  public let content: Content
  public let customPicker: Bool
  /// A list that grows with the library: its picker has a search field.
  public let searchable: Bool
  public let optionsFrom: Options
  public internal(set) var introduced: Introduced
  /// VoiceOver adjusts it by swiping (stars, segments).
  public let adjustable: Bool

  let active: @Sendable (SearchFilters) -> Bool
  let activeIn: @Sendable (SearchScope) -> Bool
  let clearing: @Sendable (inout SearchFilters) -> Void
  let tokening: @Sendable (SearchFilters) -> [FieldToken]
  let removing: (@Sendable (FieldToken, inout SearchFilters) -> Void)?
  let listing: @Sendable (SearchOptions) -> [WidgetOption]?
  let choosing: @Sendable (SearchFilters) -> Set<String>
  let selecting: @Sendable (WidgetOption, inout SearchFilters) -> Void
  let without: @Sendable (SearchOptions) -> Int?
  let activeSymbol: @Sendable (SearchFilters) -> String?
  let has: @Sendable (SearchAvailability, _ wholeScope: Bool) -> Bool?
  let supporting: @Sendable (SearchScope) -> Bool
  let needs: @Sendable (SearchServer) -> Bool
  /// Its options are people: typing shows their faces.
  public let faces: Bool
  /// Typed text to options, where a widget matches in its own way (When's years, decades and months); nil matches the options'
  /// names by the fuzzy rule.
  let typing: (@Sendable (String, SearchOptions, TypingWords) -> [TypedOption])?

  init(
    _ id: SearchWidgetID, name: String, shortName: String? = nil, icon: String, kind: Kind, section: SearchSection,
    binds: Set<String>, sizes: [WidgetSize], defaultSize: WidgetSize, content: Content = .generic, customPicker: Bool = false,
    searchable: Bool = false, optionsFrom: Options = .none, introduced: Introduced = .shown, adjustable: Bool = false,
    isActive: @escaping @Sendable (SearchFilters) -> Bool, activeIn: @escaping @Sendable (SearchScope) -> Bool = { _ in false },
    clear: @escaping @Sendable (inout SearchFilters) -> Void, tokens: @escaping @Sendable (SearchFilters) -> [FieldToken],
    remove: (@Sendable (FieldToken, inout SearchFilters) -> Void)? = nil,
    options: @escaping @Sendable (SearchOptions) -> [WidgetOption]? = { _ in [] },
    selected: @escaping @Sendable (SearchFilters) -> Set<String> = { _ in [] },
    select: @escaping @Sendable (WidgetOption, inout SearchFilters) -> Void = { _, _ in },
    countWithout: @escaping @Sendable (SearchOptions) -> Int? = { _ in nil },
    activeIcon: @escaping @Sendable (SearchFilters) -> String? = { _ in nil },
    has: @escaping @Sendable (SearchAvailability, Bool) -> Bool?,
    supports: @escaping @Sendable (SearchScope) -> Bool = { _ in true },
    requires: @escaping @Sendable (SearchServer) -> Bool = { _ in true }, faces: Bool = false,
    typing: (@Sendable (String, SearchOptions, TypingWords) -> [TypedOption])? = nil
  ) {
    self.id = id
    self.name = name
    self.shortName = shortName ?? name
    self.icon = icon
    self.kind = kind
    self.section = section
    self.binds = binds
    self.sizes = sizes
    self.defaultSize = defaultSize
    self.content = content
    self.customPicker = customPicker
    self.searchable = searchable
    self.optionsFrom = optionsFrom
    self.introduced = introduced
    self.adjustable = adjustable
    active = isActive
    self.activeIn = activeIn
    clearing = clear
    tokening = tokens
    removing = remove
    listing = options
    choosing = selected
    selecting = select
    without = countWithout
    activeSymbol = activeIcon
    self.has = has
    supporting = supports
    needs = requires
    self.faces = faces
    self.typing = typing
  }

  // MARK: Binding to the filters

  public func isActive(_ filters: SearchFilters) -> Bool { active(filters) }

  /// Active because of the page: a person page's own person.
  public func isActive(_ filters: SearchFilters, in scope: SearchScope) -> Bool { active(filters) || activeIn(scope) }

  public func clear(_ filters: inout SearchFilters) { clearing(&filters) }
  public func tokens(_ filters: SearchFilters) -> [FieldToken] { tokening(filters) }

  /// One token's value; a widget with one value clears.
  public func remove(_ token: FieldToken, from filters: inout SearchFilters) {
    if let removing { removing(token, &filters) } else { clearing(&filters) }
  }

  /// Nil while its server list is on its way. A toggle has its one option; text has none.
  public func options(_ options: SearchOptions) -> [WidgetOption]? { listing(options) }
  public func selected(_ filters: SearchFilters) -> Set<String> { choosing(filters) }

  /// Chooses it, or takes it back if it was chosen: a multi adds or removes it, a single replaces its value, a toggle flips.
  public func select(_ option: WidgetOption, in filters: inout SearchFilters) { selecting(option, &filters) }

  /// How many photos there would be without this filter, from what is loaded: nil where a list cannot tell (it leaves out
  /// photos with no value, or counts a photo twice). "Nothing matches" then offers Clear filters.
  public func countWithout(_ options: SearchOptions) -> Int? { without(options) }

  /// The symbol it shows: its icon, or its active one.
  public func symbol(_ filters: SearchFilters) -> String { active(filters) ? activeSymbol(filters) ?? icon : icon }

  /// The first chosen face, drawn in place of the icon.
  public func activeFace(_ filters: SearchFilters) -> PersonProfile? { tokening(filters).lazy.compactMap(\.face).first }

  public func accessibilityValue(_ filters: SearchFilters) -> [WidgetText] { tokening(filters).map(\.text) }

  // MARK: Where it shows

  public func fixedBy(_ scope: SearchScope) -> Bool { scope.fixedSections.contains(section) }
  public func supports(_ scope: SearchScope) -> Bool { supporting(scope) }
  public func requires(_ server: SearchServer) -> Bool { needs(server) }

  /// Hidden where the page fixes it or does not support it, where the server lacks it, or where the whole scope has none of
  /// it; greyed where only the other filters leave none (#910). Server gates fail closed: an answer that lacks its dimension
  /// hides it. One that is on always shows, so it can be changed or cleared. Unknown availability shows.
  public func availability(
    _ filters: SearchFilters, in scope: SearchScope, on server: SearchServer, wholeScope: SearchAvailability?,
    current: SearchAvailability?
  ) -> SearchSectionState {
    if fixedBy(scope) || !supports(scope) || !requires(server) { return .hidden }
    if isActive(filters, in: scope) { return .available }
    if let wholeScope {
      guard let some = has(wholeScope, true) else { return .hidden }
      if !some { return .hidden }
    }
    if let current {
      guard let some = has(current, false) else { return .hidden }
      if !some { return .greyed }
    }
    return .available
  }

  // MARK: Typing

  /// Its options that match what was typed, as typing's Filters rows: each adds the option. Server lists
  /// match by the fuzzy rule; fixed choices and toggles by their name in the reader's language, from three letters typed; a
  /// widget with its own way (When) by that. Ratings and texts are not typed.
  public func suggest(
    _ text: String, _ options: SearchOptions, _ words: TypingWords, filters: SearchFilters = SearchFilters()
  ) -> [TypingItem] {
    let typed = Fuzzy.words(text)
    guard !typed.isEmpty else { return [] }
    let found: [TypedOption]
    if let typing {
      found = typing(text, options, words)
    } else {
      switch (optionsFrom, kind) {
      case (.server, _):
        found = (listing(options) ?? []).compactMap { option in
          Fuzzy.score(option.name, text).map { TypedOption(option, name: option.name, score: $0) }
        }
      case (.fixed, _), (_, .toggle):
        guard typed.joined().count >= 3 else { return [] }
        found = (listing(options) ?? []).compactMap { option in
          if case .stars = option.label { return nil }
          let name = words.name(option.label)
          return Fuzzy.score(name, text).map { TypedOption(option, name: name, score: $0) }
        }
      default: found = []
      }
    }
    return found.map { row($0, filters) }
  }

  /// Every option, unranked: what `@` and `#` list before a name follows them.
  public func suggestAll(_ options: SearchOptions, _ words: TypingWords, filters: SearchFilters = SearchFilters()) -> [TypingItem] {
    (listing(options) ?? []).map { row(TypedOption($0, name: $0.name, score: FuzzyScore(prefixes: 0, exact: 0)), filters) }
  }

  private func row(_ typed: TypedOption, _ filters: SearchFilters) -> TypingItem {
    let option = typed.option
    let icon: TypingIcon = faces ? .face(option.face, isPet: option.symbol == "pawprint") : .symbol(option.symbol ?? self.icon)
    var item = TypingItem(
      id: "\(id.rawValue):\(option.id)", title: .plain(option.label), subtitle: option.parent.map { .plain(.verbatim($0)) },
      icon: icon, count: option.count, primary: .addFilter(id, option)
    )
    item.isChosen = selected(filters).contains(option.id)
    item.isGreyed = option.count == 0 && !item.isChosen
    item.name = typed.name
    item.score = typed.score
    return item
  }
}

/// An option typing found, by the name it was found by and how well.
public struct TypedOption: Sendable {
  public let option: WidgetOption
  public let name: String
  public let score: FuzzyScore

  public init(_ option: WidgetOption, name: String, score: FuzzyScore) {
    self.option = option
    self.name = name
    self.score = score
  }
}

/// What the catalogue starts with and Reset brings back.
public struct WidgetEntry: Hashable, Codable, Sendable {
  public let id: SearchWidgetID
  public let size: WidgetSize
  public init(_ id: SearchWidgetID, _ size: WidgetSize) {
    self.id = id
    self.size = size
  }
}

extension SearchWidget {
  public static var all: [SearchWidget] { SearchWidgetID.allCases.map(\.descriptor) }

  /// Every widget at its default size, in the catalogue's order.
  public static var defaultLayout: [WidgetEntry] { all.map { WidgetEntry($0.id, $0.defaultSize) } }

  /// The three the owner named; Tags is one edit away.
  public static let defaultQuick: [SearchWidgetID] = [.people, .when, .places]
}

// MARK: The search state, through the catalogue

/// A widget as one page shows it. A hidden one is not listed at all.
public struct SearchWidgetState: Hashable, Sendable {
  public let id: SearchWidgetID
  public let isActive: Bool
  /// False is greyed: nothing to choose, because of the other filters.
  public let isEnabled: Bool
  /// Favorites as two choices, because a member shares theirs here.
  public var isDivided = false

  /// The widget as this page shows it.
  public var descriptor: SearchWidget { isDivided ? .dividedFavorites : id.descriptor }
}

extension SearchState {
  /// Those of `ids` that show on this page, in that order. Stock Immich has no options, so no widget that lists the server's.
  public func widgets(
    _ ids: [SearchWidgetID] = SearchWidgetID.allCases, in scope: SearchScope, on server: SearchServer, options: SearchOptions,
    wholeScope: SearchAvailability?
  ) -> [SearchWidgetState] {
    // Once chosen it stays, so that it can be changed back.
    let isShared = scope.offersSharedFavorites
      && ((wholeScope ?? options.availability)?.hasSharedFavorites == true || filters.favorites == .shared)
    return ids.compactMap { id in
      let isDivided = id == .favorites && isShared, widget = isDivided ? .dividedFavorites : id.descriptor
      if !options.facetsSupported && widget.optionsFrom == .server { return nil }
      let shown = widget.availability(filters, in: scope, on: server, wholeScope: wholeScope, current: options.availability)
      guard shown != .hidden else { return nil }
      return SearchWidgetState(id: widget.id, isActive: widget.isActive(filters, in: scope), isEnabled: shown == .available, isDivided: isDivided)
    }
  }

  /// Those that are on and that this page does not fix.
  public func activeWidgets(in scope: SearchScope) -> [SearchWidgetID] {
    SearchWidget.all.filter { $0.isActive(filters) && !$0.fixedBy(scope) }.map(\.id)
  }

  /// One per value, in the catalogue's order; never the page's own.
  public func tokens(in scope: SearchScope) -> [FieldToken] {
    activeWidgets(in: scope).flatMap { $0.descriptor.tokens(filters) }
  }

  public mutating func clear(_ widget: SearchWidgetID) { widget.descriptor.clear(&filters) }
  public mutating func remove(_ token: FieldToken) { token.widget.descriptor.remove(token, from: &filters) }
}

// MARK: The catalogue

/// Ids of a place or a camera: the country or make, then the city or model.
private let part = "\u{1F}"

private func joined(_ a: String, _ b: String?) -> String { b.map { a + part + $0 } ?? a }

private func split(_ id: String) -> (String, String?) {
  let parts = id.components(separatedBy: part)
  return (parts[0], parts.count > 1 ? parts[1] : nil)
}

/// A toggle's one option.
private let on = "on"

extension SearchWidget {
  static let people = SearchWidget(
    .people, name: "people", icon: "person.crop.circle", kind: .multi, section: .people, binds: ["people"],
    sizes: [.tile, .small, .medium, .large], defaultSize: .small, content: .custom([.small, .medium, .large]), customPicker: true,
    searchable: true, optionsFrom: .server,
    isActive: { !$0.people.isEmpty }, activeIn: { $0.fixedPerson(named: nil) != nil }, clear: { $0.clearPeople() },
    tokens: { $0.people.map { FieldToken(.people, id: $0.filterId, text: .verbatim($0.name), face: $0.profile) } },
    remove: { token, filters in
      if let person = filters.people.first(where: { $0.filterId == token.id }) { filters.toggle(person) }
    },
    options: { options in
      options.lists.people?.map {
        WidgetOption(
          id: $0.person.filterId, label: .verbatim($0.person.name), count: $0.count, face: $0.person.profile,
          symbol: $0.isPet == true ? "pawprint" : nil)
      }
    },
    selected: { Set($0.people.map(\.filterId)) },
    select: { option, filters in filters.toggle(SearchPerson(filterId: option.id, name: option.name, profile: option.face)) },
    has: { a, _ in a.hasPeople },
    faces: true
  )

  static let when = SearchWidget(
    .when, name: "when", icon: "calendar", kind: .range, section: .when, binds: ["date"], sizes: [.tile, .small, .medium, .large],
    defaultSize: .small, content: .custom([.small, .medium, .large]), customPicker: true, optionsFrom: .server,
    isActive: { $0.date != nil }, clear: { $0.date = nil },
    tokens: { filters in filters.date.map { [FieldToken(.when, id: "date", text: .date($0))] } ?? [] },
    options: { options in
      options.lists.months.map {
        WhenSheet($0).years.map { WidgetOption(id: "\($0.year)", label: .date(.year($0.year)), count: $0.count) }
      }
    },
    selected: { filters in
      switch filters.date {
      case let .year(year): ["\(year)"]
      case let .month(year, month): ["\(year)-\(month)"]
      case let .decade(year): ["\(year)s"]
      default: []
      }
    },
    select: { option, filters in
      if option.id.hasSuffix("s"), let decade = Int(option.id.dropLast()) {
        return filters.date = WhenSheet.toggled(.decade(decade), filters.date)
      }
      let parts = option.id.split(separator: "-").compactMap { Int($0) }
      guard let year = parts.first else { return }
      let date = parts.count > 1 ? SearchDate.month(year: year, month: parts[1]) : .year(year)
      filters.date = WhenSheet.toggled(date, filters.date)
    },
    // Every photo has a month, and the months leave out When's own filter.
    countWithout: { options in options.lists.months?.reduce(0) { $0 + $1.count } },
    has: { a, _ in a.hasAssets },
    typing: { text, options, words in SuggestionMatcher.typedDates(text, options.lists.months ?? [], monthNames: words.monthNames) }
  )

  static let places = SearchWidget(
    .places, name: "places", icon: "mappin.and.ellipse", kind: .single, section: .places, binds: ["place"],
    sizes: [.tile, .small, .medium, .large], defaultSize: .medium, content: .custom([.small, .medium, .large]),
    customPicker: true, searchable: true, optionsFrom: .server,
    isActive: { $0.place != nil }, clear: { $0.place = nil },
    tokens: { filters in filters.place.map { [FieldToken(.places, id: "place", text: .verbatim($0.label))] } ?? [] },
    options: { options in
      options.lists.countries?.flatMap { country in
        [WidgetOption(id: country.name, label: .verbatim(country.name), count: country.count)]
          + (country.cities ?? []).map {
            WidgetOption(id: joined(country.name, $0.name), label: .verbatim($0.name), count: $0.count, parent: country.name)
          }
      }
    },
    selected: { filters in filters.place.flatMap { place in place.country.map { [joined($0, place.city)] } } ?? [] },
    select: { option, filters in
      let (country, city) = split(option.id)
      filters.place = PlacesSheet.toggled(SearchPlace(country: country, city: city), filters.place)
    },
    has: { a, _ in a.hasPlaces }
  )

  static let favorites = favorites(shared: false)

  /// Favorites where a member shares theirs with the viewer: two choices in place of the switch.
  static let dividedFavorites = favorites(shared: true)

  private static func favorites(shared: Bool) -> SearchWidget {
    @Sendable func options(_ mine: String, _ others: String) -> [WidgetOption] {
      [WidgetOption(id: on, label: .key(mine))] + (shared ? [WidgetOption(id: "shared", label: .key(others))] : [])
    }
    return SearchWidget(
      .favorites, name: "favorites", icon: "heart", kind: shared ? .single : .toggle, section: .favorites,
      binds: ["favoritesOnly", "sharedFavorites"], sizes: [.tile, .strip], defaultSize: .tile, optionsFrom: shared ? .fixed : .none,
      isActive: { $0.favoritesOnly }, clear: { $0.favorites = .all },
      tokens: { filters in
        switch filters.favorites {
        case .all: []
        case .mine: [FieldToken(.favorites, id: on, text: .key("favorites"))]
        case .shared: [FieldToken(.favorites, id: "shared", text: .key("filter_shared_favorites"))]
        }
      },
      // Under the widget's own name, so short; typing says them whole.
      options: { _ in shared ? options("search_mode_favorites_mine", "search_mode_favorites_shared") : options("favorites", "") },
      selected: { filters in
        switch filters.favorites {
        case .all: []
        case .mine: [on]
        case .shared: ["shared"]
        }
      },
      select: { option, filters in
        let choice = option.id == "shared" ? SearchFavorites.shared : .mine
        filters.favorites = filters.favorites == choice ? .all : choice
      },
      activeIcon: { _ in "heart.fill" },
      // Somebody else's are reason enough to show it.
      has: { a, _ in a.hasFavorites || shared && a.hasSharedFavorites },
      typing: { text, _, words in
        guard Fuzzy.words(text).joined().count >= 3 else { return [] }
        return options("favorites", "filter_shared_favorites").compactMap { option in
          let name = words.name(option.label)
          return Fuzzy.score(name, text).map { TypedOption(option, name: name, score: $0) }
        }
      }
    )
  }

  static let mediaType = SearchWidget(
    .mediaType, name: "search_mode_photo_or_video", shortName: "media_type", icon: "photo", kind: .single, section: .mediaType,
    binds: ["mediaType"], sizes: [.tile, .strip, .row], defaultSize: .strip, optionsFrom: .fixed, adjustable: true,
    isActive: { $0.mediaType != .all }, clear: { $0.mediaType = .all },
    tokens: { filters in
      filters.mediaType == .all ? [] : [FieldToken(.mediaType, id: "type", text: .key(SearchWidget.key(filters.mediaType)))]
    },
    options: { options in
      [SearchMediaType.image, .video].map { type in
        WidgetOption(
          id: type.rawValue, label: .key(SearchWidget.key(type)),
          count: options.lists.mediaTypes.flatMap { SearchWidget.count(type, $0) }, symbol: type == .video ? "video" : "photo")
      }
    },
    selected: { $0.mediaType == .all ? [] : [$0.mediaType.rawValue] },
    select: { option, filters in
      guard let type = SearchMediaType(rawValue: option.id) else { return }
      filters.mediaType = filters.mediaType == type ? .all : type
    },
    // Every photo is one or the other, and the list leaves out its own filter.
    countWithout: { options in
      guard let types = options.lists.mediaTypes else { return nil }
      return types.reduce(Optional(0)) { sum, type in sum.flatMap { s in type.count.map { s + $0 } } }
    },
    activeIcon: { $0.mediaType == .video ? "video" : "photo" },
    has: { a, whole in whole ? a.hasImages && a.hasVideos : a.hasImages || a.hasVideos }
  )

  static let archived = toggle(
    .archived, name: "archived", icon: "archivebox", section: .archived, binds: ["archivedOnly"], isOn: \.archivedOnly,
    set: { $0.archivedOnly = $1 }, has: { _, _ in true })

  static let rating = SearchWidget(
    .rating, name: "rating", shortName: "filter_sheet_deep_rating_section", icon: "star", kind: .single, section: .rating,
    binds: ["minRating"], sizes: [.tile, .strip, .row], defaultSize: .row, content: .custom([.row]), optionsFrom: .fixed,
    adjustable: true,
    isActive: { $0.minRating != nil }, clear: { $0.minRating = nil },
    tokens: { filters in filters.minRating.map { [FieldToken(.rating, id: "rating", text: .stars($0))] } ?? [] },
    // All five always show, whatever the counts.
    options: { options in
      (1...5).map { stars in
        WidgetOption(id: "\(stars)", label: .stars(stars), count: options.lists.ratings?.first { $0.stars == stars }?.count)
      }
    },
    selected: { filters in filters.minRating.map { ["\($0)"] } ?? [] },
    select: { option, filters in if let stars = Int(option.id) { filters.minRating = toggledRating(stars, filters.minRating) } },
    activeIcon: { _ in "star.fill" },
    has: { a, _ in a.hasRatings }
  )

  static let tags = SearchWidget(
    .tags, name: "tags", icon: "tag", kind: .multi, section: .tags, binds: ["tags"], sizes: [.tile, .strip, .small, .medium],
    defaultSize: .strip, customPicker: true, searchable: true, optionsFrom: .server,
    isActive: { !$0.tags.isEmpty }, clear: { $0.clearTags() },
    tokens: { $0.tags.map { FieldToken(.tags, id: $0.id, text: .verbatim("#\($0.value)")) } },
    remove: { token, filters in if let tag = filters.tags.first(where: { $0.id == token.id }) { filters.toggle(tag) } },
    options: { options in
      options.lists.tags?.map { WidgetOption(id: $0.tag.id, label: .verbatim($0.tag.value), count: $0.count) }
    },
    selected: { Set($0.tags.map(\.id)) },
    select: { option, filters in filters.toggle(SearchTag(id: option.id, value: option.name)) },
    has: { a, _ in a.hasTags }
  )

  static let camera = SearchWidget(
    .camera, name: "camera", icon: "camera", kind: .single, section: .camera, binds: ["camera"], sizes: [.tile, .strip, .small],
    defaultSize: .strip, searchable: true, optionsFrom: .server,
    isActive: { $0.camera != nil }, clear: { $0.camera = nil },
    tokens: { filters in filters.camera == nil ? [] : [FieldToken(.camera, id: "camera", text: .verbatim(filters.cameraLabel))] },
    options: { options in
      options.lists.cameras?.flatMap { make in
        [WidgetOption(id: make.name, label: .verbatim(make.name), count: make.count)]
          + (make.models ?? []).map {
            WidgetOption(id: joined(make.name, $0.name), label: .verbatim($0.name), count: $0.count, parent: make.name)
          }
      }
    },
    selected: { filters in filters.camera.map { [joined($0.make, $0.model)] } ?? [] },
    select: { option, filters in
      let (make, model) = split(option.id)
      filters.camera = CameraSection.toggled(SearchCamera(make: make, model: model), filters.camera)
    },
    has: { a, _ in a.hasCameras }
  )

  static let text = SearchWidget(
    .text, name: "filter_text", icon: "text.viewfinder", kind: .text, section: .text, binds: ["text"],
    sizes: [.tile, .strip, .row], defaultSize: .row, content: .custom([.row]), customPicker: true, searchable: true,
    isActive: { !$0.text.isEmpty }, clear: { $0.text = SearchText() },
    tokens: { filters in
      [("ocr", filters.text.ocr), ("fileName", filters.text.fileName), ("description", filters.text.description)]
        .compactMap { id, text in nonBlank(text).map { FieldToken(.text, id: id, text: .verbatim("“\($0)”")) } }
    },
    remove: { token, filters in
      switch token.id {
      case "ocr": filters.text.ocr = nil
      case "fileName": filters.text.fileName = nil
      case "description": filters.text.description = nil
      default: filters.text = SearchText()
      }
    },
    has: { _, _ in true }
  )

  static let albums = SearchWidget(
    .albums, name: "albums", icon: "rectangle.stack", kind: .single, section: .albums, binds: ["album"], sizes: [.tile, .strip],
    defaultSize: .tile, optionsFrom: .fixed,
    isActive: { $0.album != .any }, clear: { $0.album = .any },
    tokens: { filters in
      filters.album == .any ? [] : [FieldToken(.albums, id: "album", text: .key(SearchWidget.key(filters.album)))]
    },
    options: { _ in
      [SearchAlbumFilter.inAlbum, .notInAlbum].map { WidgetOption(id: $0.rawValue, label: .key(SearchWidget.key($0))) }
    },
    selected: { $0.album == .any ? [] : [$0.album.rawValue] },
    select: { option, filters in
      guard let album = SearchAlbumFilter(rawValue: option.id) else { return }
      filters.album = filters.album == album ? .any : album
    },
    has: { a, _ in a.hasAssetsInAlbum && a.hasAssetsNotInAlbum },
    // Stock Immich drops "in an album" in silence (`SearchParams.upstreamOnly`): a filter that narrows nothing is worse than
    // none, so it is not offered there (fail closed).
    requires: { $0.isGallery }
  )

  /// Untagged goes only with the scope's last tag: under filters, it stays a choice while anything is left.
  static let untagged = toggle(
    .untagged, name: "untagged", icon: "tag.slash", section: .untagged, binds: ["untagged"], isOn: \.untagged,
    set: { $0.setUntagged($1) }, has: { a, whole in !whole || a.hasTags })

  /// Photos with a face the viewer has no name for: whose faces and names count is the server's to say. As wide as the
  /// page, or a tile: beside the switch of a strip its name is cut short.
  static let unidentifiedPeople = toggle(
    .unidentifiedPeople, name: "filter_unidentified_people", icon: "person.crop.circle.badge.questionmark",
    section: .unidentifiedPeople, binds: ["unidentifiedPeople"], sizes: [.tile, .row], defaultSize: .row,
    isOn: \.unidentifiedPeople,
    set: { $0.unidentifiedPeople = $1 }, has: { a, _ in a.hasUnidentifiedPeople }, requires: { $0.hasUnidentifiedPeople })

  /// Toggles are alike: one option, a tile or a strip, their name as their token.
  private static func toggle(
    _ id: SearchWidgetID, name: String, icon: String, activeIcon: String? = nil, section: SearchSection, binds: Set<String>,
    sizes: [WidgetSize] = [.tile, .strip], defaultSize: WidgetSize = .tile,
    isOn: KeyPath<SearchFilters, Bool> & Sendable, set: @escaping @Sendable (inout SearchFilters, Bool) -> Void,
    has: @escaping @Sendable (SearchAvailability, Bool) -> Bool?,
    requires: @escaping @Sendable (SearchServer) -> Bool = { _ in true }
  ) -> SearchWidget {
    SearchWidget(
      id, name: name, icon: icon, kind: .toggle, section: section, binds: binds, sizes: sizes, defaultSize: defaultSize,
      isActive: { $0[keyPath: isOn] }, clear: { set(&$0, false) },
      tokens: { $0[keyPath: isOn] ? [FieldToken(id, id: on, text: .key(name))] : [] },
      options: { _ in [WidgetOption(id: on, label: .key(name))] },
      selected: { $0[keyPath: isOn] ? [on] : [] },
      select: { _, filters in set(&filters, !filters[keyPath: isOn]) },
      activeIcon: { _ in activeIcon },
      has: has,
      requires: requires
    )
  }

  private static func key(_ type: SearchMediaType) -> String {
    type == .video ? "filter_sheet_media_videos" : "filter_sheet_media_photos"
  }

  private static func key(_ album: SearchAlbumFilter) -> String {
    album == .notInAlbum ? "filter_has_no_album" : "filter_has_album"
  }

  /// The server names types in capitals.
  private static func count(_ type: SearchMediaType, _ counts: [SearchNamedCount]) -> Int? {
    counts.first { $0.name.lowercased() == type.rawValue }?.count
  }
}

// MARK: Nothing matches

/// A filter to drop where nothing matches, and how many photos there would be without it.
public struct SearchWithout: Hashable, Sendable {
  public let widget: SearchWidgetID
  public let count: Int

  public init(widget: SearchWidgetID, count: Int) {
    self.widget = widget
    self.count = count
  }
}

extension SearchState {
  /// Up to two filters to drop, those that bring most back, from the options loaded (each widget's `countWithout`). None
  /// where no widget can tell: "Clear filters" is offered instead.
  public func withouts(in scope: SearchScope, options: SearchOptions) -> [SearchWithout] {
    let offered = activeWidgets(in: scope).compactMap { id in
      id.descriptor.countWithout(options).flatMap { $0 > 0 ? SearchWithout(widget: id, count: $0) : nil }
    }
    return SearchWithout.best(offered)
  }
}

extension SearchWithout {
  /// The two that bring most back; the catalogue's order breaks a tie.
  static func best(_ offered: [SearchWithout]) -> [SearchWithout] {
    Array(offered.enumerated().sorted { a, b in
      a.element.count != b.element.count ? a.element.count > b.element.count : a.offset < b.offset
    }.map(\.element).prefix(2))
  }
}
