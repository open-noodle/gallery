import SwiftUI
import UIKit

struct Flags {
  static let favorite = 1, archived = 2, trashed = 4, locked = 8
  static let local = 16 // on this phone
  static let remote = 32 // on the server
  static let others = 64 // someone else's, seen through a space
  static let gone = 128
}

/// Days since 1970 in the local calendar. Plain arithmetic, so 200,000 rows cost nothing.
enum Day {
  static func civil(_ z0: Int) -> (y: Int, m: Int, d: Int) {
    let z = z0 + 719468
    let era = (z >= 0 ? z : z - 146096) / 146097
    let doe = z - era * 146097
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    let mp = (5 * doy + 2) / 153
    let m = mp < 10 ? mp + 3 : mp - 9
    return (yoe + era * 400 + (m <= 2 ? 1 : 0), m, doy - (153 * mp + 2) / 5 + 1)
  }

  static func from(_ y0: Int, _ m: Int, _ d: Int) -> Int {
    let y = m <= 2 ? y0 - 1 : y0
    let era = (y >= 0 ? y : y - 399) / 400
    let yoe = y - era * 400
    let doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1
    return era * 146097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719468
  }

  static let today: Int = {
    let c = Calendar.current.dateComponents([.year, .month, .day], from: Date())
    return from(c.year!, c.month!, c.day!)
  }()

  static func weekday(_ d: Int) -> Int { ((d % 7) + 11) % 7 } // 0 = Sunday
  static func length(_ y: Int, _ m: Int) -> Int { from(m == 12 ? y + 1 : y, m == 12 ? 1 : m + 1, 1) - from(y, m, 1) }

  static let months = DateFormatter().monthSymbols!
  static let shortMonths = DateFormatter().shortMonthSymbols!
  static let initials = DateFormatter().veryShortMonthSymbols!
  static let days = DateFormatter().weekdaySymbols!
  static let shortDays = DateFormatter().shortWeekdaySymbols!

  static func long(_ day: Int) -> String {
    let c = civil(day)
    return c.y == civil(today).y ? "\(days[weekday(day)]) \(c.d) \(months[c.m - 1])" : "\(shortDays[weekday(day)]) \(c.d) \(months[c.m - 1]) \(c.y)"
  }

  static func plain(_ day: Int) -> String {
    let c = civil(day)
    return "\(c.d) \(months[c.m - 1]) \(c.y)"
  }

  /// What is on screen from the oldest day a to the newest b: a line to read and the year under it.
  static func range(_ a: Int, _ b: Int, _ by: Group) -> (String, String) {
    let x = civil(a), y = civil(b)
    let years = x.y == y.y ? "\(y.y)" : "\(x.y) – \(y.y)"
    switch by {
    case .year: return (years, "")
    case .month: return (x.y == y.y && x.m == y.m ? months[y.m - 1] : "\(shortMonths[x.m - 1]) – \(shortMonths[y.m - 1])", years)
    case .day:
      if a == b { return ("\(y.d) \(months[y.m - 1])", "\(days[weekday(b)]), \(y.y)") }
      return (x.y == y.y && x.m == y.m ? "\(x.d) – \(y.d) \(months[y.m - 1])" : "\(x.d) \(shortMonths[x.m - 1]) – \(y.d) \(shortMonths[y.m - 1])", years)
    }
  }

  static func month(_ m: Int) -> String { "\(months[m % 12]) \(m / 12)" }
}

struct Rng: RandomNumberGenerator {
  var s: UInt64
  mutating func next() -> UInt64 {
    s &+= 0x9E3779B97F4A7C15
    var z = s
    z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
    z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
    return z ^ (z >> 31)
  }

  mutating func int(_ n: Int) -> Int { Int(next() % UInt64(n)) }
}

extension Comparable {
  func clamped(_ a: Self, _ b: Self) -> Self { min(max(self, a), b) }
}

func photosText(_ n: Int) -> String { n == 1 ? "1 photo" : "\(n.formatted()) photos" }

typealias RGB = UInt32 // 0xRRGGBB

extension UIColor {
  convenience init(rgb: RGB, alpha: CGFloat = 1) {
    self.init(red: CGFloat((rgb >> 16) & 255) / 255, green: CGFloat((rgb >> 8) & 255) / 255, blue: CGFloat(rgb & 255) / 255, alpha: alpha)
  }
}

extension Color {
  init(rgb: RGB) { self.init(uiColor: UIColor(rgb: rgb)) }
}

struct HSV {
  var h: Float, s: Float, v: Float

  init(_ c: RGB) {
    let r = Float((c >> 16) & 255) / 255, g = Float((c >> 8) & 255) / 255, b = Float(c & 255) / 255
    let mx = max(r, g, b), mn = min(r, g, b), d = mx - mn
    v = mx
    s = mx == 0 ? 0 : d / mx
    if d == 0 {
      h = 0
    } else if mx == r {
      h = ((g - b) / d).truncatingRemainder(dividingBy: 6)
    } else if mx == g {
      h = (b - r) / d + 2
    } else {
      h = (r - g) / d + 4
    }
    if h < 0 { h += 6 }
  }

  var ui: UIColor { UIColor(hue: CGFloat(h / 6), saturation: CGFloat(s), brightness: CGFloat(v), alpha: 1) }
}

/// Caption colour taken from the photo, dark enough for white text.
func shade(_ c: RGB) -> Color {
  var h = HSV(c)
  h.v = min(h.v, 0.2)
  return Color(uiColor: h.ui)
}

func vivid(_ c: RGB) -> UIColor {
  var h = HSV(c)
  h.s = min(h.s * 1.2, 0.7)
  h.v = h.v.clamped(0.8, 0.97)
  return h.ui
}
