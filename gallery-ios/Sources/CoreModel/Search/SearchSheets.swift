import Foundation

// What the chip sheets list, from options already loaded; nothing here asks the server.

public struct PeopleSheet: Hashable, Sendable {
  /// The person page's own first, not removable.
  public let fixed: SearchPerson?
  public let selected: [SearchPerson]
  /// Those of the seven most recently updated people whom the other filters leave.
  public let recent: [SearchPersonOption]
  public let matches: [SearchPersonOption]
  /// People and pets apart: only from a server that tells them apart, while there is a pet or a choice to undo.
  public let showsType: Bool

  /// `recentIds` are profile ids, newest first.
  public init(
    _ people: [SearchPersonOption]?, filters: SearchFilters, fixed: SearchPerson?, recentIds: [String], prefs: SearchSheetPrefs,
    typed: String
  ) {
    self.fixed = fixed
    selected = filters.people.filter { $0.filterId != fixed?.filterId }
    let taken = Set(filters.people.map(\.filterId) + [fixed?.filterId].compactMap { $0 })
    let all = people ?? []
    let tellsPets = all.contains { $0.isPet != nil }
    showsType = tellsPets && (prefs.peopleType != .all || all.contains { $0.isPet == true })
    let others = all.filter { option in
      guard !taken.contains(option.person.filterId) else { return false }
      switch tellsPets ? prefs.peopleType : .all {
      case .all: return true
      case .people: return option.isPet != true
      case .pets: return option.isPet == true
      }
    }
    let isTyped = !Fuzzy.words(typed).isEmpty
    // While something is typed, the best matches first; otherwise the chosen order.
    matches = if isTyped { Fuzzy.ranked(others, typed, name: \.person.name, count: \.count) } else {
      switch prefs.peopleSort {
      // The server sends the most photographed first.
      case .count: others
      case .name:
        sortedByFoldedName(others.filter { !$0.person.name.isEmpty }) { $0.person.name } + others.filter(\.person.name.isEmpty)
      }
    }
    recent = isTyped ? [] : recentIds.prefix(7).compactMap { id in others.first { $0.person.profileId == id } }
  }

  /// Ids of the most recently updated people, for `recentIds`; those never updated are left out.
  public static func recentIds<Time: Comparable>(_ people: [(id: String, updated: Time?)]) -> [String] {
    var known: [(id: String, updated: Time, at: Int)] = []
    for (at, person) in people.enumerated() {
      if let updated = person.updated { known.append((id: person.id, updated: updated, at: at)) }
    }
    known.sort { a, b in a.updated == b.updated ? a.at < b.at : a.updated > b.updated }
    return known.prefix(7).map(\.id)
  }
}

extension SearchPerson {
  /// The person a token stands for: its picture's, else what follows the kind.
  public var profileId: String { profile?.id ?? filterId.split(separator: ":", maxSplits: 1).last.map(String.init) ?? filterId }
}

public struct PlacesSheet: Hashable, Sendable {
  public struct Row: Hashable, Sendable {
    public let country: SearchCountry
    /// What the reader sees; `country` has the stored one.
    public let name: String
    /// In order; only those that match while a city does.
    public let cities: [SearchNamedCount]
    public let isOpen: Bool
    public let isSelected: Bool
    public let canOpen: Bool
  }

  public let rows: [Row]

  /// Countries are folded, so one large one does not push the others out of reach. `open` holds those opened by hand; what
  /// was typed opens a country at the cities it matches. A country is listed under its name in `locale`, and found by that and
  /// by the stored one.
  public init(
    _ countries: [SearchCountry]?, place: SearchPlace?, open: Set<String>, sort: SearchSheetPrefs.ListSort, typed: String,
    locale: Locale = Locale(identifier: "en")
  ) {
    let isTyped = !Fuzzy.words(typed).isEmpty
    func hit(_ name: String) -> Bool { Fuzzy.score(name, typed) != nil }
    let ordered = sort == .name ? sortedByFoldedName(countries ?? []) { CountryNames.shown($0.name, in: locale) } : countries ?? []
    rows = ordered.compactMap { country in
      let name = CountryNames.shown(country.name, in: locale)
      let cities = sort == .name ? sortedByFoldedName(country.cities ?? []) { $0.name } : country.cities ?? []
      let hits = isTyped ? cities.filter { hit($0.name) } : []
      guard hit(name) || hit(country.name) || !hits.isEmpty else { return nil }
      return Row(
        country: country, name: name, cities: hits.isEmpty ? cities : hits, isOpen: !hits.isEmpty || open.contains(country.name),
        isSelected: place?.country == country.name && place?.city == nil, canOpen: !cities.isEmpty
      )
    }
  }

  /// What the sheet opens with: the country of the chosen city.
  public static func initiallyOpen(_ place: SearchPlace?) -> Set<String> {
    place?.city == nil ? [] : Set([place?.country].compactMap { $0 })
  }

  /// Tapping the chosen one again clears it.
  public static func toggled(_ tapped: SearchPlace, _ current: SearchPlace?) -> SearchPlace? {
    current?.country == tapped.country && current?.city == tapped.city ? nil : tapped
  }
}

public struct WhenSheet: Hashable, Sendable {
  public struct Year: Hashable, Sendable {
    public let year: Int
    public let count: Int
    /// The months with photos, January is 1; the others are greyed.
    public let months: Set<Int>
  }

  /// Newest first.
  public let years: [Year]

  public init(_ months: [SearchMonth]?) {
    years = Dictionary(grouping: months ?? [], by: \.year).map { year, months in
      Year(year: year, count: months.reduce(0) { $0 + $1.count }, months: Set(months.filter { $0.count > 0 }.map(\.month)))
    }.sorted { $0.year > $1.year }
  }

  /// The year that opens with the sheet.
  public static func initiallyOpen(_ date: SearchDate?) -> Int? {
    switch date {
    case let .year(year), let .month(year, _): year
    default: nil
    }
  }

  public static func toggled(_ tapped: SearchDate, _ current: SearchDate?) -> SearchDate? { current == tapped ? nil : tapped }
}

/// Tags that are not chosen yet and match what was typed, the best matches first.
public func tagChoices(_ tags: [SearchTagOption]?, filters: SearchFilters, typed: String) -> [SearchTagOption] {
  let chosen = Set(filters.tags.map(\.id))
  return Fuzzy.ranked((tags ?? []).filter { !chosen.contains($0.tag.id) }, typed, name: \.tag.value, count: \.count)
}

public struct CameraSection: Hashable, Sendable {
  /// Before "Show more": a library with hundreds of makes would bury what comes below.
  public static let folded = 5
  public let makes: [SearchCameraMake]
  /// How many more there are, shown or not.
  public let more: Int

  /// The chosen camera is listed even when nothing offers it any more, so it can be cleared, and stays while folded.
  public init(_ offered: [SearchCameraMake]?, chosen: SearchCamera?, showsAll: Bool) {
    var rows = offered ?? []
    if let chosen, !rows.contains(where: { $0.name == chosen.make }) {
      rows.append(SearchCameraMake(chosen.make, models: chosen.model.map { [SearchNamedCount($0)] } ?? []))
    }
    more = max(0, rows.count - Self.folded)
    makes =
      showsAll ? rows : rows.enumerated().filter { $0.offset < Self.folded || $0.element.name == chosen?.make }.map(\.element)
  }

  public static func toggled(_ tapped: SearchCamera, _ current: SearchCamera?) -> SearchCamera? {
    current == tapped ? nil : tapped
  }
}

/// At least this many stars; tapping the minimum again clears it.
public func toggledRating(_ star: Int, _ current: Int?) -> Int? { current == star ? nil : star }
