import Foundation

/// How a level groups its photos.
public enum Grouping: Int, Sendable { case day, month, year }

/// Days since 1970, wall-clock time. Plain arithmetic, so 200,000 rows cost nothing.
public enum Day {
  public static func civil(_ day: Int) -> (y: Int, m: Int, d: Int) {
    let z = day + 719468
    let era = (z >= 0 ? z : z - 146096) / 146097
    let doe = z - era * 146097
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    let mp = (5 * doy + 2) / 153
    let m = mp < 10 ? mp + 3 : mp - 9
    return (yoe + era * 400 + (m <= 2 ? 1 : 0), m, doy - (153 * mp + 2) / 5 + 1)
  }

  public static func from(_ year: Int, _ m: Int, _ d: Int) -> Int {
    let y = m <= 2 ? year - 1 : year
    let era = (y >= 0 ? y : y - 399) / 400
    let yoe = y - era * 400
    let doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1
    return era * 146097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719468
  }

  /// Year * 12 + month - 1.
  public static func month(_ day: Int) -> Int {
    let c = civil(day)
    return c.y * 12 + c.m - 1
  }

  static func weekday(_ d: Int) -> Int { ((d % 7) + 11) % 7 } // 0 is Sunday
  static func length(_ y: Int, _ m: Int) -> Int { from(m == 12 ? y + 1 : y, m == 12 ? 1 : m + 1, 1) - from(y, m, 1) }
}

/// The words of dates, in one language, each in the order and form the language has for it: never put together by hand,
/// which read "Sunday 29 November" in American English. `today` decides where a year is left out.
public struct DateText: Sendable {
  /// As a month is named on its own: some languages name it otherwise inside a date.
  public let months: [String], shortMonths: [String]
  let initials: [String]
  let today: Int
  private let formats: Formats

  public init(locale: Locale = .current, today: Int? = nil) {
    let f = DateFormatter()
    f.locale = locale
    f.calendar = Calendar(identifier: .gregorian)
    func names(_ list: [String]?, _ n: Int) -> [String] { list.flatMap { $0.count == n ? $0 : nil } ?? (1...n).map { "\($0)" } }
    months = names(f.standaloneMonthSymbols, 12)
    shortMonths = names(f.shortStandaloneMonthSymbols, 12)
    initials = names(f.veryShortStandaloneMonthSymbols, 12)
    formats = Formats(locale)
    let c = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day], from: Date())
    self.today = today ?? Day.from(c.year ?? 1970, c.month ?? 1, c.day ?? 1)
  }

  /// A day with its weekday, and its year where it is not this one: "Sunday, November 29", "Sun, January 5, 2025".
  public func long(_ day: Int) -> String {
    formats.span(day, day, Day.civil(day).y == Day.civil(today).y ? "EEEEdMMMM" : "EEEdMMMMy")
  }

  /// What is on screen from the oldest day a to the newest b: a line to read, the years under it, and the two as one line
  /// where they stand together. A list in another order hands them over the other way round.
  func range(_ a: Int, _ b: Int, _ by: Grouping) -> (main: String, under: String, whole: String) {
    let lo = min(a, b), hi = max(a, b)
    let x = Day.civil(lo), y = Day.civil(hi)
    let years = formats.span(lo, hi, "y"), sameMonth = x.y == y.y && x.m == y.m
    // Across years the language puts each year with its own day or month, and nothing is left to say under the line.
    let under = x.y == y.y ? years : ""
    switch by {
    case .year: return (years, "", years)
    case .month:
      return (formats.span(lo, hi, sameMonth ? "MMMM" : "MMM"), under, formats.span(lo, hi, sameMonth ? "MMMMy" : "MMMy"))
    case .day:
      // No weekday: one day reads as long as several, so the line does not grow and shrink as it rolls (owner, 2026-12-05).
      return (formats.span(lo, hi, sameMonth ? "dMMMM" : "dMMM"), under, formats.span(lo, hi, sameMonth ? "dMMMMy" : "dMMMy"))
    }
  }

  /// Year * 12 + month - 1, as the language names a month of a year: "November 2026", "2026年11月".
  public func month(_ m: Int) -> String {
    let day = Day.from(m / 12, m % 12 + 1, 1)
    return formats.span(day, day, "MMMMy")
  }

  /// The language's own forms, one interval formatter per template, made once and shared: formatting only reads them.
  private final class Formats: @unchecked Sendable {
    private let locale: Locale
    private let lock = NSLock()
    private var made: [String: DateIntervalFormatter] = [:]

    init(_ locale: Locale) { self.locale = locale }

    /// From day a to day b, both wall-clock days; one day where they are the same.
    func span(_ a: Int, _ b: Int, _ template: String) -> String {
      lock.lock()
      defer { lock.unlock() }
      let f = made[template] ?? make(template)
      // Noon, so that no zone rule moves it to another day.
      func date(_ day: Int) -> Date { Date(timeIntervalSince1970: Double(day) * 86_400 + 43_200) }
      return f.string(from: date(a), to: date(b))
    }

    private func make(_ template: String) -> DateIntervalFormatter {
      let f = DateIntervalFormatter()
      var calendar = Calendar(identifier: .gregorian)
      calendar.timeZone = .gmt
      calendar.locale = locale
      f.locale = locale
      f.calendar = calendar
      f.timeZone = .gmt
      f.dateTemplate = template
      made[template] = f
      return f
    }
  }
}

extension Comparable {
  func clamped(_ a: Self, _ b: Self) -> Self { min(max(self, a), b) }
}

/// Last index whose value is not above v, never below 0.
func floorIndex<T: Comparable>(_ a: [T], _ v: T) -> Int {
  var lo = 0, hi = a.count
  while lo < hi {
    let m = (lo + hi) / 2
    if a[m] <= v { lo = m + 1 } else { hi = m }
  }
  return max(0, lo - 1)
}
