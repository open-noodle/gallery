import CoreAPI
import CoreModel
import Foundation

// Which loop a memory gets. The web and Android have the same rules and run the same cases: gallery-android/fixtures/memory_collage.

/// How light and how colourful a photo is on average, 0 to 1.
struct MusicLook: Equatable {
  let light, colour: Double

  /// From the first bytes of its thumbhash.
  init?(_ hash: [UInt8]?) {
    guard let hash, hash.count >= 5 else { return nil }
    let header = Int(hash[0]) | Int(hash[1]) << 8 | Int(hash[2]) << 16
    let l = Double(header & 63) / 63, p = Double(header >> 6 & 63) / 31.5 - 1, q = Double(header >> 12 & 63) / 31.5 - 1
    let blue = l - 2 / 3 * p, red = (3 * l - blue + q) / 2
    let channels = [red, red - q, blue].map { min(1, max(0, $0)) }
    light = l
    colour = channels.max()! - channels.min()!
  }
}

struct MusicFacts {
  struct Photo {
    let isVideo: Bool
    /// The wall clock where it was taken, in milliseconds.
    let at: Int64
    /// The moment, in milliseconds.
    let taken: Int64
    let look: MusicLook?
  }

  let isBirthday: Bool
  /// What the server names a memory that a rule made.
  let rule, theme, season: String?
  /// The country this device is set to, such as US.
  let region: String?
  let photos: [Photo]
  /// Today, in milliseconds.
  let now: Int64

  init(isBirthday: Bool, rule: String?, theme: String?, season: String?, region: String?, photos: [Photo], now: Int64) {
    self.isBirthday = isBirthday
    self.rule = rule
    self.theme = theme
    self.season = season
    self.region = region
    self.photos = photos
    self.now = now
  }

  init(_ memory: Memory, now: Date = .now, region: String? = Locale.current.region?.identifier) {
    struct Written: Decodable {
      struct Context: Decodable { let theme, season: String? }
      let ruleId: String?
      let context: Context?
    }
    let written = try? JSONDecoder().decode(Written.self, from: memory.data)
    self.init(
      isBirthday: memory.kind == .birthday, rule: written?.ruleId, theme: written?.context?.theme, season: written?.context?.season, region: region,
      photos: memory.photos.map {
        Photo(isVideo: $0.facts.kind == .video, at: $0.localDateTime ?? $0.facts.createdAt, taken: $0.facts.createdAt, look: MusicLook($0.facts.thumbHash))
      },
      now: Int64(now.timeIntervalSince1970 * 1000)
    )
  }

  private static func mean(_ numbers: [Double], or none: Double) -> Double { numbers.isEmpty ? none : numbers.reduce(0, +) / Double(numbers.count) }

  private static var calendar: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC")!
    return calendar
  }

  private static func date(_ milliseconds: Int64) -> Date { Date(timeIntervalSince1970: Double(milliseconds) / 1000) }

  /// The day alone decides, so these are few, and days that mean the same nearly everywhere. Month and day.
  private static let holidays = [
    ("sleigh", [1224, 1225, 1226]), ("midnight", [1231, 101]), ("moon", [1031]), ("letter", [214]), ("parade", [704]),
  ]

  /// The holiday all the photos are from. The Fourth of July is one only in the United States: see the design doc.
  private func holiday(_ calendar: Calendar) -> String? {
    guard !photos.isEmpty else { return nil }
    let days = Set(photos.map { photo in
      let day = calendar.dateComponents([.month, .day], from: Self.date(photo.at))
      return day.month! * 100 + day.day!
    })
    guard let holiday = Self.holidays.first(where: { days.isSubset(of: $0.1) })?.0 else { return nil }
    let isAmerican = region == "US" && photos.allSatisfy { (-10 * 3_600_000 ... -4 * 3_600_000).contains($0.at - $0.taken) }
    return holiday != "parade" || isAmerican ? holiday : nil
  }

  /// The id of a loop: the one with the most points, and of a draw the first.
  var track: String {
    let calendar = Self.calendar
    let nights = Self.mean(photos.map { [20, 21, 22, 23, 0, 1, 2, 3, 4].contains(calendar.component(.hour, from: Self.date($0.at))) ? 1 : 0 }, or: 0)
    let years = photos.map(\.at).max().map { calendar.component(.year, from: Self.date(now)) - calendar.component(.year, from: Self.date($0)) } ?? 0
    let looks = photos.compactMap(\.look), light = Self.mean(looks.map(\.light), or: 0.5), colour = Self.mean(looks.map(\.colour), or: 0.25)
    let trips: Set = ["recent_trip", "trip_anniversary", "random_place", "place_over_years", "on_this_day_place"]
    let rule = rule ?? "", theme = theme ?? "", holiday = holiday(calendar)
    func points(_ worth: (Int, Bool)...) -> Int { worth.reduce(0) { $0 + ($1.1 ? $1.0 : 0) } }
    let all = [
      ("daylight", points((3, trips.contains(rule)), (3, theme == "mountains"), (1, nights < 0.5), (1, light >= 0.55))),
      ("sunday", points((3, years >= 8), (3, ["sunset", "food"].contains(theme)), (1, colour < 0.12))),
      ("stars", points((4, ["person_throwback", "person_over_years"].contains(rule)))),
      ("neon", points((4, theme == "city_night"), (3, nights >= 0.5), (1, light < 0.35))),
      ("finish", points((10, isBirthday), (4, ["video_moments", "people_together"].contains(rule)), (2, photos.count(where: \.isVideo) >= 3))),
    ] + Self.holidays.map { ($0.0, points((9, $0.0 == holiday))) } + [
      ("spring", points((5, season == "spring"))),
      ("summer", points((5, season == "summer" || theme == "beach"))),
      ("fall", points((5, season == "autumn"))),
      ("frost", points((5, season == "winter" || theme == "snow"))),
    ]
    let most = all.map(\.1).max()
    return all.first { $0.1 == most }!.0
  }
}
