import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// Dates, numbers and distances of a recap, in the reader's language. A recap's days are those of the photos' own places, so no zone
/// moves them.
public struct RecapWords: Sendable {
  public let strings: Strings
  let isYear: Bool

  public init(_ strings: Strings, year: Int?) {
    self.strings = strings
    isYear = year != nil
  }

  private var locale: Locale { strings.locale.locale }

  private var style: Date.FormatStyle {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    calendar.locale = locale
    return Date.FormatStyle(locale: locale, calendar: calendar, timeZone: .gmt)
  }

  private static func noon(_ day: CalendarDay) -> Date { Date(timeIntervalSince1970: Double(day.number) * 86_400 + 43_200) }

  /// With its year where the recap is of more than one.
  public func day(_ day: CalendarDay) -> String {
    let style = style.month(.wide).day()
    return Self.noon(day).formatted(isYear ? style : style.year())
  }

  public func month(_ month: Int, _ width: Date.FormatStyle.Symbol.Month = .wide) -> String {
    Self.noon(CalendarDay(year: 2024, month: min(max(month, 1), 12), day: 15)).formatted(style.month(width))
  }

  /// A month of a year, or a year of all time.
  public func period(_ period: Int, _ width: Date.FormatStyle.Symbol.Month = .wide) -> String { isYear ? month(period, width) : "\(period)" }

  public func hour(_ hour: Int) -> String { Date(timeIntervalSince1970: Double(hour) * 3600).formatted(style.hour()) }
  public func number(_ number: Int) -> String { number.formatted(.number.locale(locale)) }
  public func percent(_ share: Double) -> String { share.formatted(.percent.precision(.fractionLength(0)).locale(locale)) }

  /// In miles where people think in them.
  public func distance(_ kilometers: Int) -> String {
    let inMiles = locale.measurementSystem != .metric
    let length = Measurement(value: Double(kilometers), unit: UnitLength.kilometers)
    return (inMiles ? length.converted(to: .miles) : length).formatted(
      .measurement(width: .abbreviated, usage: .asProvided, numberFormatStyle: .number.precision(.fractionLength(0))).locale(locale))
  }

  /// Hours, or minutes where there is less than one.
  public func length(seconds: Double) -> String {
    let inMinutes = seconds < 3600
    return Measurement(value: inMinutes ? max(1, seconds / 60) : seconds / 3600, unit: inMinutes ? UnitDuration.minutes : .hours).formatted(
      .measurement(width: .wide, usage: .asProvided, numberFormatStyle: .number.precision(.fractionLength(0))).locale(locale))
  }

  public func photos(_ count: Int) -> String { strings(S.memory_assets_count, ["count": .number(count)]) }
  public func days(_ count: Int) -> String { strings(S.recap_day_count, ["count": .number(count)]) }
  public func title(_ year: Int?) -> String { year.map { strings(S.recap_cover_year, ["year": .text("\($0)")]) } ?? strings(S.recap_all_time) }
  public func joined(_ parts: String?...) -> String { parts.compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ") }

  // MARK: What several lines say

  /// Under the map: what its headline does not say.
  public func travels(_ recap: Recap) -> (title: String, text: String) {
    let cities = strings(S.recap_cities, ["count": .number(recap.cityCount)]), isAbroad = recap.countryCount > 1
    return (
      isAbroad ? countries(recap.countryCount) : cities,
      joined(
        isAbroad ? cities : nil, recap.tripCount > 0 ? strings(S.recap_trips, ["count": .number(recap.tripCount)]) : nil,
        recap.kilometers > 0 ? strings(S.recap_distance, ["distance": .text(distance(recap.kilometers))]) : nil)
    )
  }

  public func countries(_ count: Int) -> String { strings(S.recap_countries, ["count": .number(count)]) }

  /// Against the year before. Nil without one, and where it rounds to nothing.
  public func change(_ recap: Recap) -> String? {
    guard let before = recap.previousCount, before > 0 else { return nil }
    let change = Double(recap.count) / Double(before) - 1
    if abs(change) < 0.005 { return nil }
    return strings(change > 0 ? S.recap_more_than_before : S.recap_less_than_before, ["percent": .text(percent(abs(change)))])
  }

  public struct Record: Hashable, Sendable {
    public let value: String, label: String
  }

  public func records(_ recap: Recap) -> [Record] {
    var found: [Record] = []
    if let busiest = recap.busiestDay {
      found.append(Record(value: photos(busiest.count), label: strings(S.recap_record_day, ["date": .text(day(busiest.day))])))
    }
    if let streak = recap.longestStreak { found.append(Record(value: days(streak), label: strings(S.recap_record_streak))) }
    if let pause = recap.longestBreak { found.append(Record(value: days(pause), label: strings(S.recap_record_break))) }
    if recap.videoSeconds > 0 { found.append(Record(value: length(seconds: recap.videoSeconds), label: strings(S.recap_record_video))) }
    return found
  }
}

extension Recap {
  /// Up to `count` different photos from all over it.
  public func spread(_ count: Int) -> [RecapPhoto] {
    var seen: Set<RemoteId> = []
    let all = (periods.map(\.photo) + [firstPhoto, lastPhoto]).compactMap { $0 }.filter { $0.photo.id.map { seen.insert($0).inserted } ?? false }
    return all.count <= count ? all : (0..<count).map { all[$0 * all.count / count] }
  }

  /// For every day of the year, whether it has a photo.
  public var dots: [Bool] {
    guard let year else { return [] }
    let taken = Set(days.map(\.number)), first = CalendarDay(year: year, month: 1, day: 1).number
    return (first..<CalendarDay(year: year + 1, month: 1, day: 1).number).map(taken.contains)
  }

  /// The one with the most photos.
  public var busiestPeriod: Int? { periods.indices.max { periods[$0].count < periods[$1].count } }
  public var busiestHour: Int? { hours.indices.max { hours[$0] < hours[$1] } }
}
