import Foundation

// What a search holds (21): the filters, a text query or a reference photo, and the sort. One per screen; what the screen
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

public struct SearchFilters: Hashable, Sendable {
  public private(set) var people: [SearchPerson] = []
  public private(set) var tags: [SearchTag] = []
  public private(set) var untagged = false
  public var place: SearchPlace?
  public var camera: SearchCamera?
  /// At least this many stars.
  public var minRating: Int?
  public var mediaType = SearchMediaType.all
  public var favoritesOnly = false
  public var album = SearchAlbumFilter.any
  public var archivedOnly = false
  public var text = SearchText()
  public var date: SearchDate?

  public init() {}
  public var isEmpty: Bool { self == SearchFilters() }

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

  /// Enter on plain text. A different query starts over at relevance; `@` and `#` text only narrows the suggestions and
  /// never runs. True when it was taken, so the field empties.
  @discardableResult public mutating func submit(_ typed: String) -> Bool {
    let text = dartTrim(typed)
    guard let first = text.unicodeScalars.first, first != "@", first != "#" else { return false }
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

  /// Backspace takes the token only when there is nothing left to delete. True when it did.
  public mutating func backspace(field: String) -> Bool {
    guard field.isEmpty, isQueryMode else { return false }
    clearQuery()
    return true
  }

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
