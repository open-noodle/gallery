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

/// The words of dates, in one language. `today` decides where a year is left out.
public struct DateText: Sendable {
  public let months: [String], shortMonths: [String]
  let initials: [String], days: [String], shortDays: [String]
  let today: Int

  public init(locale: Locale = .current, today: Int? = nil) {
    let f = DateFormatter()
    f.locale = locale
    f.calendar = Calendar(identifier: .gregorian)
    func names(_ list: [String]?, _ n: Int) -> [String] { list.flatMap { $0.count == n ? $0 : nil } ?? (1...n).map { "\($0)" } }
    months = names(f.monthSymbols, 12)
    shortMonths = names(f.shortMonthSymbols, 12)
    initials = names(f.veryShortMonthSymbols, 12)
    days = names(f.weekdaySymbols, 7)
    shortDays = names(f.shortWeekdaySymbols, 7)
    let c = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day], from: Date())
    self.today = today ?? Day.from(c.year ?? 1970, c.month ?? 1, c.day ?? 1)
  }

  public func long(_ day: Int) -> String {
    let c = Day.civil(day)
    return c.y == Day.civil(today).y
      ? "\(days[Day.weekday(day)]) \(c.d) \(months[c.m - 1])" : "\(shortDays[Day.weekday(day)]) \(c.d) \(months[c.m - 1]) \(c.y)"
  }

  /// What is on screen from the oldest day a to the newest b: a line to read and the year under it. A list in another
  /// order hands them over the other way round.
  func range(_ a: Int, _ b: Int, _ by: Grouping) -> (String, String) {
    let x = Day.civil(min(a, b)), y = Day.civil(max(a, b))
    let years = x.y == y.y ? "\(y.y)" : "\(x.y) – \(y.y)"
    switch by {
    case .year: return (years, "")
    case .month:
      return (x.y == y.y && x.m == y.m ? months[y.m - 1] : "\(shortMonths[x.m - 1]) – \(shortMonths[y.m - 1])", years)
    case .day:
      // No weekday: one day reads as long as several, so the line does not grow and shrink as it rolls (owner, 2026-12-05).
      if a == b { return ("\(y.d) \(months[y.m - 1])", years) }
      let line =
        x.y == y.y && x.m == y.m
        ? "\(x.d) – \(y.d) \(months[y.m - 1])" : "\(x.d) \(shortMonths[x.m - 1]) – \(y.d) \(shortMonths[y.m - 1])"
      return (line, years)
    }
  }

  public func month(_ m: Int) -> String { "\(months[m % 12]) \(m / 12)" }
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
