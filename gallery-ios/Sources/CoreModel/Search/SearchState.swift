import Foundation

// What a search holds: the filters, a text query or a reference photo, and the sort. One per screen; what the screen
// itself fixes is its `SearchScope`, never here. Ported from `mobile/lib/gallery/search`.

/// Newest and oldest sort by date; relevance exists only with a query.
public enum SearchSort: String, CaseIterable, Sendable { case newest, oldest, relevance }

public enum SearchMediaType: String, CaseIterable, Sendable { case all, image, video }

public enum SearchAlbumFilter: String, CaseIterable, Sendable { case any, inAlbum, notInAlbum }

public enum SearchQuickRange: String, CaseIterable, Sendable { case today, thisWeek, thisMonth, thisYear }

/// Whose picture an option or a selected person shows: a space person's never comes from the owner's endpoint.
public struct PersonProfile: Hashable, Sendable {
  public enum Kind: Hashable, Sendable { case person, spacePerson }
  public let id: String
  public let kind: Kind
  public let space: String?
  public init(id: String, kind: Kind, space: String? = nil) {
    self.id = id
    self.kind = kind
    self.space = space
  }
}

/// A selected person. `filterId` is what the server said to send: a `person:` or `space-person:` token in shared scopes, a
/// bare id in owner and space scopes; never the id of a row in an older server's list.
public struct SearchPerson: Hashable, Sendable {
  public let filterId: String
  public let name: String
  public let profile: PersonProfile?
  public init(filterId: String, name: String, profile: PersonProfile? = nil) {
    self.filterId = filterId
    self.name = name
    self.profile = profile
  }
}

public struct SearchTag: Hashable, Sendable {
  public let id: String
  public let value: String
  public init(id: String, value: String) {
    self.id = id
    self.value = value
  }
}

/// One place at a time: a whole country, or a city with its country.
public struct SearchPlace: Hashable, Sendable {
  public let country: String?
  public let state: String?
  public let city: String?
  public init(country: String? = nil, state: String? = nil, city: String? = nil) {
    self.country = country
    self.state = state
    self.city = city
  }

  public var label: String { city ?? state ?? country ?? "" }
}

/// A make alone is any model of it.
public struct SearchCamera: Hashable, Sendable {
  public let make: String
  public let model: String?
  public init(make: String, model: String? = nil) {
    self.make = make
    self.model = model
  }
}

/// Three texts, all of which may be set at once.
public struct SearchText: Hashable, Sendable {
  public var ocr: String?
  public var fileName: String?
  public var description: String?
  public init(ocr: String? = nil, fileName: String? = nil, description: String? = nil) {
    self.ocr = ocr
    self.fileName = fileName
    self.description = description
  }

  /// Set and not only spaces, trimmed.
  var values: [String] { [ocr, fileName, description].compactMap(nonBlank) }
  public var isEmpty: Bool { values.isEmpty }
}

func nonBlank(_ text: String?) -> String? {
  let trimmed = text.map(dartTrim) ?? ""
  return trimmed.isEmpty ? nil : trimmed
}

/// Whole days, both ends included. An open end has no day.
public struct SearchDays: Hashable, Sendable {
  public let first: CalendarDay?
  public let last: CalendarDay?
}

/// One period at a time: choosing one replaces the other.
public enum SearchDate: Hashable, Sendable {
  case year(Int)
  case month(year: Int, month: Int)
  /// Typed in the field: its first year.
  case decade(Int)
  case quick(SearchQuickRange)
  /// At least one end is set.
  case custom(from: CalendarDay?, to: CalendarDay?)

  public var isCustom: Bool { if case .custom = self { true } else { false } }

  /// Quick ranges end today.
  public func days(today: CalendarDay) -> SearchDays {
    switch self {
    case let .year(y): SearchDays(first: CalendarDay(year: y, month: 1, day: 1), last: CalendarDay(year: y, month: 12, day: 31))
    case let .month(y, m): SearchDays(first: CalendarDay(year: y, month: m, day: 1), last: .lastDay(year: y, month: m))
    case let .decade(y):
      SearchDays(first: CalendarDay(year: y, month: 1, day: 1), last: CalendarDay(year: y + 9, month: 12, day: 31))
    case .quick(.today): SearchDays(first: today, last: today)
    case .quick(.thisWeek): SearchDays(first: today.adding(1 - today.weekday), last: today)
    case .quick(.thisMonth): SearchDays(first: CalendarDay(year: today.year, month: today.month, day: 1), last: today)
    case .quick(.thisYear): SearchDays(first: CalendarDay(year: today.year, month: 1, day: 1), last: today)
    case let .custom(from, to): SearchDays(first: from, last: to)
    }
  }

  /// A range's first day set by hand: an end before it moves along.
  public static func custom(_ date: SearchDate?, from: CalendarDay) -> SearchDate {
    guard case let .custom(_, to?) = date else { return .custom(from: from, to: nil) }
    return .custom(from: from, to: max(from, to))
  }

  public static func custom(_ date: SearchDate?, to: CalendarDay) -> SearchDate {
    guard case let .custom(from?, _) = date else { return .custom(from: nil, to: to) }
    return .custom(from: min(from, to), to: to)
  }
}

/// Everything, the viewer's own favorites, or those and the ones members share with the viewer in a space
/// (specs/2026-12-05-shared-favorites-design.md).
public enum SearchFavorites: Hashable, Sendable, CaseIterable { case all, mine, shared }

public struct SearchFilters: Hashable, Sendable {
  public internal(set) var people: [SearchPerson] = []
  public private(set) var tags: [SearchTag] = []
  public private(set) var untagged = false
  public var place: SearchPlace?
  public var camera: SearchCamera?
  /// At least this many stars.
  public var minRating: Int?
  public var mediaType = SearchMediaType.all
  public var favoritesOnly = false { didSet { if !favoritesOnly { sharedFavorites = false } } }
  /// With `favoritesOnly`: also those members share. Only a page that offers them asks for them (`offersSharedFavorites`).
  public private(set) var sharedFavorites = false
  public var album = SearchAlbumFilter.any
  /// Shared favorites live on the timeline, which this leaves: of the two, the one chosen last holds.
  public var archivedOnly = false { didSet { if archivedOnly { sharedFavorites = false } } }
  /// Photos with a face the viewer has no name for.
  public var unidentifiedPeople = false
  public var text = SearchText()
  public var date: SearchDate?

  public init() {}
  public var isEmpty: Bool { self == SearchFilters() }

  public var favorites: SearchFavorites {
    get { !favoritesOnly ? .all : sharedFavorites ? .shared : .mine }
    set {
      if newValue == .shared { archivedOnly = false }
      favoritesOnly = newValue != .all
      sharedFavorites = newValue == .shared
    }
  }

  public mutating func toggle(_ person: SearchPerson) {
    if people.contains(where: { $0.filterId == person.filterId }) {
      people.removeAll { $0.filterId == person.filterId }
    } else {
      people.append(person)
    }
  }

  /// Choosing a tag turns untagged off.
  public mutating func toggle(_ tag: SearchTag) {
    if tags.contains(where: { $0.id == tag.id }) { tags.removeAll { $0.id == tag.id } } else { tags.append(tag) }
    untagged = false
  }

  /// Untagged clears the chosen tags.
  public mutating func setUntagged(_ value: Bool) {
    untagged = value
    if value { tags = [] }
  }

  public mutating func clearPeople() { people = [] }
  public mutating func clearTags() { tags = [] }
}

/// A text or a reference photo, never both.
public enum SearchQuery: Hashable, Sendable {
  case none
  case text(String)
  case similar(RemoteId)
}

public struct SearchState: Hashable, Sendable {
  public var filters = SearchFilters()
  public private(set) var query = SearchQuery.none
  public private(set) var sort = SearchSort.newest

  public init() {}

  /// Results come from smart search.
  public var isQueryMode: Bool { query != .none }
  public var isEmpty: Bool { filters.isEmpty && !isQueryMode }

  /// What the sort menu offers.
  public var sorts: [SearchSort] { isQueryMode ? SearchSort.allCases : [.newest, .oldest] }

  /// Enter on plain text. A different query starts over at relevance; text after a typing prefix (`@`, `#`, `/`, `>`) only
  /// narrows the panel and never runs. True when it was taken, so the field empties.
  @discardableResult public mutating func submit(_ typed: String) -> Bool {
    let text = dartTrim(typed)
    guard let first = text.unicodeScalars.first, !"@#/>".unicodeScalars.contains(first) else { return false }
    if query != .text(text) {
      query = .text(text)
      sort = .relevance
    }
    return true
  }

  /// Similar photos: photos only, by relevance, in place of any text.
  public mutating func setReference(_ photo: RemoteId) {
    query = .similar(photo)
    filters.mediaType = .image
    sort = .relevance
  }

  /// Removing the query token, by its button or backspace in an empty field. Relevance means nothing without a query. A
  /// reference photo takes the photos only it brought along, so search is unfiltered again unless other chips were added.
  public mutating func clearQuery() {
    if case .similar = query, filters.mediaType == .image { filters.mediaType = .all }
    query = .none
    if sort == .relevance { sort = .newest }
  }

  public mutating func setSort(_ value: SearchSort) { if sorts.contains(value) { sort = value } }

  /// A suggestion that was tapped. `fixed` is a person page's person, who is in every request already.
  public mutating func pick(_ suggestion: SearchSuggestion, fixed: SearchPerson? = nil) {
    switch suggestion {
    case let .person(option):
      let known = filters.people.map(\.filterId) + [fixed?.filterId].compactMap { $0 }
      if !known.contains(option.person.filterId) { filters.toggle(option.person) }
    case let .tag(option): if !filters.tags.contains(where: { $0.id == option.tag.id }) { filters.toggle(option.tag) }
    case let .place(place, _): filters.place = place
    case let .date(date, _): filters.date = date
    case let .smartSearch(text): submit(text)
    }
  }
}

// MARK: Saving

// A search is saved with the shell and read back by this version or a later one. A key that is missing, or a value this
// version does not know, is its default: what a later version adds is lost, never the whole search.

extension SearchSort: Codable {}
extension SearchMediaType: Codable {}
extension SearchAlbumFilter: Codable {}
extension SearchQuickRange: Codable {}
extension PersonProfile.Kind: Codable {}
extension PersonProfile: Codable {}
extension SearchPerson: Codable {}
extension SearchTag: Codable {}
extension SearchPlace: Codable {}
extension SearchCamera: Codable {}
extension SearchText: Codable {}
extension SearchDate: Codable {}
extension SearchQuery: Codable {}

extension CalendarDay: Codable {
  private enum Keys: String, CodingKey { case year, month, day }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: Keys.self)
    self.init(
      year: try box.decode(Int.self, forKey: .year), month: try box.decode(Int.self, forKey: .month), day: try box.decode(Int.self, forKey: .day)
    )
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(year, forKey: .year)
    try box.encode(month, forKey: .month)
    try box.encode(day, forKey: .day)
  }
}

/// Each element on its own: one this version cannot read is left out, the others are kept.
private struct Lenient<T: Decodable>: Decodable {
  let value: T?
  init(from decoder: any Decoder) throws { value = try? T(from: decoder) }
}

extension KeyedDecodingContainer {
  /// The value, or nil when it is missing or cannot be read.
  func lenient<T: Decodable>(_ type: T.Type, _ key: Key) -> T? { (try? decodeIfPresent(Lenient<T>.self, forKey: key))??.value }

  func lenientList<T: Decodable>(_ type: T.Type, _ key: Key) -> [T] {
    ((try? decodeIfPresent([Lenient<T>].self, forKey: key)) ?? nil)?.compactMap(\.value) ?? []
  }
}

extension SearchFilters: Codable {
  private enum Keys: String, CodingKey {
    case people, tags, untagged, place, camera, minRating, mediaType, favoritesOnly, sharedFavorites, album, archivedOnly, unidentifiedPeople, text, date
  }

  public init(from decoder: any Decoder) throws {
    self.init()
    let box = try decoder.container(keyedBy: Keys.self)
    people = box.lenientList(SearchPerson.self, .people)
    tags = box.lenientList(SearchTag.self, .tags)
    untagged = box.lenient(Bool.self, .untagged) ?? false
    if untagged { tags = [] }
    place = box.lenient(SearchPlace.self, .place)
    camera = box.lenient(SearchCamera.self, .camera)
    minRating = box.lenient(Int.self, .minRating)
    mediaType = box.lenient(SearchMediaType.self, .mediaType) ?? .all
    favoritesOnly = box.lenient(Bool.self, .favoritesOnly) ?? false
    album = box.lenient(SearchAlbumFilter.self, .album) ?? .any
    archivedOnly = box.lenient(Bool.self, .archivedOnly) ?? false
    if favoritesOnly, !archivedOnly { sharedFavorites = box.lenient(Bool.self, .sharedFavorites) ?? false }
    unidentifiedPeople = box.lenient(Bool.self, .unidentifiedPeople) ?? false
    text = box.lenient(SearchText.self, .text) ?? SearchText()
    date = box.lenient(SearchDate.self, .date)
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(people, forKey: .people)
    try box.encode(tags, forKey: .tags)
    try box.encode(untagged, forKey: .untagged)
    try box.encodeIfPresent(place, forKey: .place)
    try box.encodeIfPresent(camera, forKey: .camera)
    try box.encodeIfPresent(minRating, forKey: .minRating)
    try box.encode(mediaType, forKey: .mediaType)
    try box.encode(favoritesOnly, forKey: .favoritesOnly)
    // Left out while off, so a search without it is stored as it always was.
    if sharedFavorites { try box.encode(true, forKey: .sharedFavorites) }
    try box.encode(album, forKey: .album)
    try box.encode(archivedOnly, forKey: .archivedOnly)
    try box.encode(unidentifiedPeople, forKey: .unidentifiedPeople)
    try box.encode(text, forKey: .text)
    try box.encodeIfPresent(date, forKey: .date)
  }
}

extension SearchState: Codable {
  private enum Keys: String, CodingKey { case filters, query, sort }

  public init(from decoder: any Decoder) throws {
    self.init()
    let box = try decoder.container(keyedBy: Keys.self)
    filters = box.lenient(SearchFilters.self, .filters) ?? SearchFilters()
    query = box.lenient(SearchQuery.self, .query) ?? .none
    // Only a sort the menu offers: relevance without a query is none.
    setSort(box.lenient(SearchSort.self, .sort) ?? .newest)
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(filters, forKey: .filters)
    try box.encode(query, forKey: .query)
    try box.encode(sort, forKey: .sort)
  }
}
