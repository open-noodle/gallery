// The field's suggestions (21.1). Matching is local, over the narrowed lists already loaded: with Kyoto chosen, `@a` offers
// only people in Kyoto, and typing sends nothing.

public enum SearchSuggestion: Hashable, Sendable {
  case person(SearchPersonOption)
  case tag(SearchTagOption)
  /// A whole country, or a city with its country.
  case place(SearchPlace, count: Int?)
  case date(SearchDate, count: Int)
  /// Runs a smart search.
  case smartSearch(String)
}

public struct SearchSuggestions: Hashable, Sendable {
  public var people: [SearchPersonOption] = []
  public var tags: [SearchTagOption] = []
  public var places: [SearchSuggestion] = []
  public var dates: [SearchSuggestion] = []
  /// Plain text only, never for `@` and `#`.
  public var smartSearch: String?
  /// A list that was matched against is on its way: "nothing matches" is not known yet.
  public var isLoading = false
  public var hasFailed = false

  public init() {}
  public var isEmpty: Bool { people.isEmpty && tags.isEmpty && places.isEmpty && dates.isEmpty && smartSearch == nil }
}

public struct SuggestionMatcher: Sendable {
  /// Per group of plain text.
  public static let groupLimit = 3
  /// For `@` and `#`.
  public static let prefixLimit = 8
  public static let englishMonths = [
    "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
  ]

  /// In the display language, January first. English names match too.
  let monthNames: [String]
  public init(monthNames: [String] = englishMonths) { self.monthNames = monthNames }

  public func match(_ raw: String, _ options: SearchOptions) -> SearchSuggestions {
    var found = SearchSuggestions()
    func needs(_ lists: [SearchDimension]) {
      found.isLoading = lists.contains(where: options.isPending)
      found.hasFailed = lists.contains(where: options.hasFailed)
    }
    let text = dartTrim(raw)
    switch text.unicodeScalars.first {
    case nil: break
    case "@":
      found.people = people(String(text.unicodeScalars.dropFirst()), options, Self.prefixLimit)
      needs([.people])
    case "#":
      found.tags = tags(String(text.unicodeScalars.dropFirst()), options, Self.prefixLimit)
      needs([.tags])
    default:
      found.people = people(text, options, Self.groupLimit)
      found.tags = tags(text, options, Self.groupLimit)
      found.places = places(text, options)
      found.dates = dates(text, options)
      found.smartSearch = text
      needs([.people, .tags, .places, .time])
    }
    return found
  }

  private func people(_ query: String, _ options: SearchOptions, _ limit: Int) -> [SearchPersonOption] {
    Self.ranked(options.lists.people ?? [], query, name: \.person.name, count: \.count, limit)
  }

  private func tags(_ query: String, _ options: SearchOptions, _ limit: Int) -> [SearchTagOption] {
    Self.ranked(options.lists.tags ?? [], query, name: \.tag.value, count: \.count, limit)
  }

  /// City or country, of every country.
  private func places(_ query: String, _ options: SearchOptions) -> [SearchSuggestion] {
    let all = (options.lists.countries ?? []).flatMap { country in
      [(SearchPlace(country: country.name), country.count)]
        + (country.cities ?? []).map { (SearchPlace(country: country.name, city: $0.name), $0.count) }
    }
    return Self.ranked(all, query, name: \.0.label, count: \.1, Self.groupLimit).map { .place($0.0, count: $0.1) }
  }

  private func dates(_ text: String, _ options: SearchOptions) -> [SearchSuggestion] {
    let months = options.lists.months ?? []
    let years = Dictionary(months.map { ($0.year, $0.count) }, uniquingKeysWith: +)
    let query = text.lowercased()
    if let decade = Self.decade(query) {
      let count = years.reduce(0) { $0 + ((decade..<decade + 10).contains($1.key) ? $1.value : 0) }
      return count == 0 ? [] : [.date(.decade(decade), count: count)]
    }
    if (1...4).contains(query.utf16.count), query.utf8.allSatisfy({ (0x30...0x39).contains($0) }) {
      return years.keys.filter { String($0).hasPrefix(query) }.sorted(by: >).prefix(Self.groupLimit)
        .map { .date(.year($0), count: years[$0] ?? 0) }
    }
    guard let month = month(query) else { return [] }
    return months.filter { $0.month == month && $0.count > 0 }.sorted { $0.year > $1.year }.prefix(Self.groupLimit)
      .map { .date(.month(year: $0.year, month: $0.month), count: $0.count) }
  }

  /// `2020s`, or `20s` for the same: two digits are 20xx.
  private static func decade(_ query: String) -> Int? {
    let units = Array(query.utf8)
    guard units.last == 0x73, units.count == 3 || units.count == 5, units[units.count - 2] == 0x30,
          let start = Int(query.dropLast()), units[0] != 0x2B, units[0] != 0x2D else { return nil }
    return units.count == 5 ? start : 2000 + start
  }

  /// A month name's first two letters or more.
  private func month(_ query: String) -> Int? {
    guard query.utf16.count >= 2, query.unicodeScalars.allSatisfy({ $0.properties.generalCategory.isLetter }) else { return nil }
    let typed = foldedUnits(query)
    for names in [monthNames, Self.englishMonths] {
      if let at = names.prefix(12).firstIndex(where: { foldedUnits($0).startsWith(typed) }) { return at + 1 }
    }
    return nil
  }

  /// Names that start with the query, then those with a word that does, then those that contain it; within each the most
  /// photos first.
  private static func ranked<T>(_ items: [T], _ query: String, name: (T) -> String, count: (T) -> Int?, _ limit: Int) -> [T] {
    let q = foldedUnits(dartTrim(query))
    func score(_ name: [UInt16]) -> Int? {
      if name.startsWith(q) { return 0 }
      let separators: Set<UInt16> = [0x2D, 0x5F, 0x2F]
      let words = name.split { separators.contains($0) || Unicode.Scalar($0)?.properties.isWhitespace == true || $0 == 0xFEFF }
      if words.contains(where: { Array($0).startsWith(q) }) { return 1 }
      return name.containsRun(q) ? 2 : nil
    }
    return items.enumerated().compactMap { at, item in
      score(foldedUnits(name(item))).map { (key: ($0, -(count(item) ?? 0), at), item: item) }
    }.sorted { $0.key < $1.key }.prefix(limit).map(\.item)
  }
}

extension Unicode.GeneralCategory {
  var isLetter: Bool {
    switch self {
    case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: true
    default: false
    }
  }
}
