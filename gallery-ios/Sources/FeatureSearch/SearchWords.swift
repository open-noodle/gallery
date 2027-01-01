import CoreModel
import Foundation
import GalleryStrings
import Synchronization

/// What a search says on its page.
public enum SearchWords {
  /// The field's placeholder says where the search looks. `name` is the person's, or nil while it is not known.
  public static func placeholder(_ scope: SearchScope, name: String?, _ tr: Strings) -> String {
    switch scope {
    case .photos: tr(S.search_mode_field_hint_in, ["name": .text(tr(S.library))])
    case .album, .spaceAlbum, .space: tr(S.search_here)
    case .person, .spacePerson:
      if let name, !name.isEmpty { tr(S.search_mode_field_hint_person, ["name": .text(name)]) } else {
        tr(S.search_mode_field_hint_person_unnamed)
      }
    case let .place(city): tr(S.search_mode_field_hint_in, ["name": .text(city)])
    case let .tag(path, _): tr(S.search_mode_field_hint_in, ["name": .text(TagEntry(path, ids: []).name)])
    case .favorites: tr(S.search_mode_field_hint_favorites)
    case .archive: tr(S.search_mode_field_hint_archive)
    case .videos: tr(S.search_mode_field_hint_videos)
    case .recentlyAdded: tr(S.search_mode_field_hint_recently_added)
    case .recentlyTaken: tr(S.search_mode_field_hint_recently_taken)
    }
  }

  /// The count capsule: "Searching…" until the answer for what is set has come, then the total: photos in the Library and
  /// while nothing is set, matches on a page with something set. A view other than All is named after it ("412 photos ·
  /// Months"). `total` nil while it is not known: the photos shown so far, `shown`.
  public static func count(
    busy: Bool, failed: Bool = false, total: Int?, shown: Int, scope: SearchScope, state: SearchState, grouping: String?,
    _ tr: Strings
  ) -> String {
    if busy { return tr(S.search_mode_searching) }
    // Nothing of the answer came: the photos under it are not what was asked for, so they are not counted.
    if failed { return tr(S.failed) }
    let n = total ?? shown
    let isPage = if case .photos = scope { false } else { true }
    let count = isPage && !state.isEmpty ? tr(S.search_mode_total_matches, ["count": .number(n)])
      : tr(S.memory_assets_count, ["count": .number(n)])
    guard let grouping else { return count }
    return tr(S.search_count_grouping, ["count": .text(count), "grouping": .text(grouping)])
  }

  /// The answer is in, whole, and has nothing: "nothing matches" stands in the page.
  public static func isNothing(loading: Bool, total: Int?, isComplete: Bool) -> Bool { !loading && isComplete && total == 0 }
}

// MARK: The catalogue's words: descriptors keep string keys and values, the screen puts them in words.

extension SearchWords {
  /// A key the catalogue names, in this locale; the key itself where en.json has none (the catalogue test forbids that).
  public static func key(_ key: String, _ tr: Strings) -> String { S.named(key).map { tr($0) } ?? key }

  public static func text(_ text: WidgetText, _ tr: Strings) -> String {
    switch text {
    case let .verbatim(words): words
    case let .key(name): key(name, tr)
    case let .stars(n): tr(S.filter_chip_rating, ["rating": .number(n)])
    case let .date(date): self.date(date, tr)
    }
  }

  /// "2024", "June 2024", "2020s", "This week", "1 Jun 2024 to 3 Jun 2024".
  public static func date(_ date: SearchDate, _ tr: Strings) -> String {
    switch date {
    case let .year(year): "\(year)"
    case let .month(year, month): "\(monthName(month, tr)) \(year)"
    case let .decade(year): "\(year)s"
    case let .quick(range): quick(range, tr)
    case let .custom(from, to):
      switch (from, to) {
      case let (from?, to?): tr(S.search_filter_date_interval, ["start": .text(day(from, tr)), "end": .text(day(to, tr))])
      case let (from?, nil): tr(S.search_filter_date_since, ["date": .text(day(from, tr))])
      case let (nil, to?): tr(S.search_filter_date_until, ["date": .text(day(to, tr))])
      case (nil, nil): tr(S.date_range)
      }
    }
  }

  public static func quick(_ range: SearchQuickRange, _ tr: Strings) -> String {
    switch range {
    case .today: tr(S.filter_sheet_when_today)
    case .thisWeek: tr(S.filter_sheet_when_week)
    case .thisMonth: tr(S.filter_sheet_when_month)
    case .thisYear: tr(S.filter_sheet_when_year)
    }
  }

  /// The month's own name, January is 1.
  public static func monthName(_ month: Int, _ tr: Strings, short: Bool = false) -> String {
    let names = monthNames(tr.locale, short: short)
    return names.indices.contains(month - 1) ? names[month - 1] : "\(month)"
  }

  /// The twelve month names of a locale, read once per locale: search asks for them on every open, and a `DateFormatter`
  /// is costly to make. Kept by the locale's tag, so a change of the app's language reads the new language's names.
  static func monthNames(_ locale: AppLocale, short: Bool) -> [String] {
    let key = MonthNamesKey(tag: locale.tag, short: short)
    if let names = monthNamesRead.withLock({ $0[key] }) { return names }
    let format = DateFormatter()
    format.locale = locale.locale
    let names = (short ? format.shortStandaloneMonthSymbols : format.standaloneMonthSymbols) ?? []
    monthNamesRead.withLock { $0[key] = names }
    return names
  }

  private struct MonthNamesKey: Hashable { let tag: String, short: Bool }
  private static let monthNamesRead = Mutex<[MonthNamesKey: [String]]>([:])

  static func day(_ day: CalendarDay, _ tr: Strings) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC") ?? .current
    guard let date = calendar.date(from: DateComponents(year: day.year, month: day.month, day: day.day)) else { return day.iso }
    var style = Date.FormatStyle(date: .abbreviated, time: .omitted, locale: tr.locale.locale, calendar: calendar)
    style.timeZone = calendar.timeZone
    return date.formatted(style)
  }

  /// What VoiceOver reads after a quick filter's name: its values, "Anna and Ben".
  public static func values(_ texts: [WidgetText], _ tr: Strings) -> String {
    let words = texts.map { text($0, tr) }
    let list = ListFormatter()
    list.locale = tr.locale.locale
    return list.string(from: words) ?? words.joined(separator: ", ")
  }

  /// What the field says briefly when a move dropped people: "Ben isn't in this space". Nil when nobody was dropped: a
  /// filter the new page fixes is only left unsent there.
  public static func dropped(_ filters: SearchFilters, into scope: SearchScope, _ tr: Strings) -> String? {
    let people = filters.people
    guard !people.isEmpty else { return nil }
    let names = values(people.map { $0.name.isEmpty ? .key("unknown") : .verbatim($0.name) }, tr)
    let key: StringKey = switch scope {
    case .space, .spacePerson: S.search_not_in_space
    case .album, .spaceAlbum: S.search_not_in_album
    case .photos: S.search_not_in_library
    default: S.search_not_searched_here
    }
    return tr(key, ["count": .number(people.count), "names": .text(names)])
  }

  /// The scope control's name for its page: its name, or what it is while the name is not known.
  public static func scopeName(_ scope: SearchScope, name: String?, _ tr: Strings) -> String {
    if let name, !name.isEmpty { return name }
    return switch scope {
    case .space, .spacePerson: tr(S.spaces_space)
    default: tr(S.album)
    }
  }

  /// The count of a picker's option: "1,234", or nothing from a server that does not count.
  public static func number(_ count: Int?, _ tr: Strings) -> String {
    count.map { $0.formatted(.number.locale(tr.locale.locale)) } ?? ""
  }
}

// MARK: Typing's words

extension SearchWords {
  /// A row's or a section's words: names as they are, keys in this locale, a recent's values joined, "Photos that look like".
  public static func typing(_ text: TypingText, _ tr: Strings) -> String {
    switch text {
    case let .plain(words): self.text(words, tr)
    case let .joined(texts): texts.map { self.text($0, tr) }.joined(separator: " · ")
    case let .counted(key, n): S.named(key).map { tr($0, ["count": .number(n)]) } ?? key
    case let .looksLike(query): tr(S.search_mode_smart_search, ["query": .text(query)])
    case let .backTo(name): tr(S.search_back_to, ["name": .text(self.text(name, tr))])
    case let .named(key, name): S.named(key).map { tr($0, ["name": .text(name)]) } ?? name
    }
  }
}
