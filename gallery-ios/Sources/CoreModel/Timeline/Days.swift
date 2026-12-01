import Foundation

/// Days as plain numbers, so 200,000 rows cost nothing and no zone can move one.
extension CalendarDay: Comparable {
  /// Days since 1970-01-01.
  public var number: Int {
    let y = month <= 2 ? year - 1 : year
    let era = (y >= 0 ? y : y - 399) / 400
    let yoe = y - era * 400
    let doy = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1
    return era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
  }

  public init(number: Int) {
    let z = number + 719_468
    let era = (z >= 0 ? z : z - 146_096) / 146_097
    let doe = z - era * 146_097
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    let mp = (5 * doy + 2) / 153
    let m = mp < 10 ? mp + 3 : mp - 9
    self.init(year: yoe + era * 400 + (m <= 2 ? 1 : 0), month: m, day: doy - (153 * mp + 2) / 5 + 1)
  }

  public init(_ date: Date, in zone: TimeZone) {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let c = calendar.dateComponents([.year, .month, .day], from: date)
    self.init(year: c.year ?? 1970, month: c.month ?? 1, day: c.day ?? 1)
  }

  public static func < (a: CalendarDay, b: CalendarDay) -> Bool { a.number < b.number }
  public func adding(_ days: Int) -> CalendarDay { CalendarDay(number: number + days) }

  /// 1 is Monday, 7 Sunday.
  public var weekday: Int { ((number % 7) + 10) % 7 + 1 }

  public static func lastDay(year: Int, month: Int) -> CalendarDay {
    CalendarDay(year: month == 12 ? year + 1 : year, month: month == 12 ? 1 : month + 1, day: 1).adding(-1)
  }

  /// `yyyy-MM-dd`, in ASCII digits whatever the locale.
  public var iso: String { "\(Self.pad(year, 4))-\(Self.pad(month, 2))-\(Self.pad(day, 2))" }

  static func pad(_ value: Int, _ width: Int) -> String {
    let digits = String(value)
    return String(repeating: "0", count: max(0, width - digits.count)) + digits
  }
}

public enum TimelineGrouping: Sendable { case day, month, year }

/// What is on screen between two days: a line to read and one under it, in the reader's language.
public struct DateRangeText: Hashable, Sendable {
  public let title: String
  public let detail: String

  /// From the oldest day to the newest, as dense as the grid is.
  public init(from a: CalendarDay, to b: CalendarDay, by grouping: TimelineGrouping, locale: Locale) {
    let names = DateNames(locale)
    let years = a.year == b.year ? "\(b.year)" : "\(a.year) – \(b.year)"
    let sameMonth = a.year == b.year && a.month == b.month
    switch grouping {
    case .year:
      title = years
      detail = ""
    case .month:
      title = sameMonth ? names.months[b.month - 1] : "\(names.shortMonths[a.month - 1]) – \(names.shortMonths[b.month - 1])"
      detail = years
    case .day:
      if a == b {
        title = "\(b.day) \(names.months[b.month - 1])"
        detail = "\(names.weekdays[b.weekday % 7]), \(b.year)"
      } else {
        title = sameMonth
          ? "\(a.day) – \(b.day) \(names.months[b.month - 1])"
          : "\(a.day) \(names.shortMonths[a.month - 1]) – \(b.day) \(names.shortMonths[b.month - 1])"
        detail = years
      }
    }
  }
}

/// Month and weekday names of a locale; weekdays start with Sunday.
struct DateNames {
  let months: [String]
  let shortMonths: [String]
  let weekdays: [String]

  init(_ locale: Locale) {
    var calendar = Calendar(identifier: .gregorian)
    calendar.locale = locale
    months = calendar.monthSymbols
    shortMonths = calendar.shortMonthSymbols
    weekdays = calendar.weekdaySymbols
  }
}
