import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// Titles and dates in the reader's language (`memory_title.widget.dart`, `memory_card_text.dart`). Dates are Gregorian, whatever
/// calendar the device has: photos and servers are.
public struct MemoryWords: Sendable {
  private let strings: Strings
  private let today: @Sendable () -> CalendarDay
  private let zone: @Sendable () -> TimeZone

  public init(
    _ strings: Strings, today: @escaping @Sendable () -> CalendarDay = { CalendarDay(Date(), in: .autoupdatingCurrent) },
    zone: @escaping @Sendable () -> TimeZone = { .autoupdatingCurrent }
  ) {
    self.strings = strings
    self.today = today
    self.zone = zone
  }

  /// `photo` adds the age on it to a birthday.
  public func title(_ memory: Memory, photo: MemoryPhoto? = nil) -> String {
    let title = MemoryFacts(json: memory.data).title(memory.kind, thisYear: today().year, photoYear: photo.map { day($0).year })
    return text(title, memory)
  }

  /// In the list many are the same number of years ago.
  public func listTitle(_ memory: Memory) -> String {
    text(MemoryFacts(json: memory.data).title(memory.kind, thisYear: today().year, prefersDate: true), memory)
  }

  public func date(_ photo: MemoryPhoto) -> String { long(day(photo)) }
  /// The day they were taken, or from which to which.
  public func dates(_ photos: [MemoryPhoto]) -> String {
    let days = photos.map(day)
    guard let first = days.min(by: { $0.number < $1.number }), let last = days.max(by: { $0.number < $1.number }) else { return "" }
    if first == last { return long(first) }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let style = Date.IntervalFormatStyle(date: .long, time: .omitted, locale: strings.locale.locale, calendar: calendar, timeZone: .gmt)
    return (Self.noon(first)..<Self.noon(last)).formatted(style)
  }
  public func day(_ photo: MemoryPhoto) -> CalendarDay { photo.day(in: zone()) }
  public func hasCake(_ memory: Memory) -> Bool { memory.kind == .birthday }

  /// What a card is, for who does not see it.
  public func label(_ memory: Memory, _ title: String) -> String {
    let word = strings(S.memory)
    return title == word ? word : "\(word), \(title)"
  }

  private func text(_ title: MemoryTitle, _ memory: Memory) -> String {
    switch title {
    case let .text(text): text
    case let .yearsAgo(years): strings(S.years_ago, ["years": .number(years)])
    case .date: long(memory.day)
    case .memory: strings(S.memory)
    case let .month(year, month): self.month(year, month)
    case let .favorites(year, month): strings(S.memory_favorites_throwback_title, ["monthYear": .text(self.month(year, month))])
    case let .videoMoments(year, month): strings(S.memory_video_moments_title, ["monthYear": .text(self.month(year, month))])
    // Years go in as text: as numbers they would be grouped.
    case let .season(season, year):
      strings(S.memory_season_recap_title, ["season": .text(strings(Self.season(season))), "year": .text("\(year)")])
    case let .theme(theme, year): strings(S.memory_themed_title, ["theme": .text(strings(Self.theme(theme))), "year": .text("\(year)")])
    case let .onThisDay(place): strings(S.memory_on_this_day_place_title, ["city": .text(place)])
    case let .recentTrip(place): strings(S.memory_recent_trip_title, ["location": .text(place)])
    case let .tripAnniversary(place): strings(S.memory_trip_anniversary_title, ["location": .text(place)])
    case let .happyBirthday(name): strings(S.memory_birthday_title, ["name": .text(name)])
    case let .together(a, b): strings(S.memory_people_together_title, ["nameA": .text(a), "nameB": .text(b)])
    case let .person(name): strings(S.memory_person_throwback_title, ["name": .text(name)])
    case let .yearRecap(year): strings(S.recap_cover_year, ["year": .text("\(year)")])
    case let .birthday(name, age):
      if let age {
        strings(S.birthday_memory_title_with_age, ["name": .text(name), "age": .number(age)])
      } else {
        strings(S.birthday_memory_title, ["name": .text(name)])
      }
    case .birthdayOfUnknown: strings(S.unknown)
    }
  }

  private static func season(_ season: MemoryTitle.Season) -> StringKey {
    switch season {
    case .spring: S.memory_season_spring
    case .summer: S.memory_season_summer
    case .autumn: S.memory_season_autumn
    case .winter: S.memory_season_winter
    }
  }

  private static func theme(_ theme: MemoryTitle.Theme) -> StringKey {
    switch theme {
    case .sunset: S.memory_theme_sunset
    case .beach: S.memory_theme_beach
    case .food: S.memory_theme_food
    case .mountains: S.memory_theme_mountains
    case .snow: S.memory_theme_snow
    case .cityNight: S.memory_theme_city_night
    }
  }

  // MARK: Dates

  private var style: Date.FormatStyle {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    calendar.locale = strings.locale.locale
    return Date.FormatStyle(locale: strings.locale.locale, calendar: calendar, timeZone: .gmt)
  }

  private func long(_ day: CalendarDay) -> String { Self.noon(day).formatted(style.year().month(.wide).day()) }

  /// "September 2025", in the order and case of the language.
  private func month(_ year: Int, _ month: Int) -> String {
    Self.noon(CalendarDay(year: year, month: month, day: 1)).formatted(style.year().month(.wide))
  }

  private static func noon(_ day: CalendarDay) -> Date { Date(timeIntervalSince1970: Double(day.number) * 86_400 + 43_200) }
}
