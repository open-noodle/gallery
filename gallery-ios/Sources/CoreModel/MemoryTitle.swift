import Foundation

/// What a memory's card says, before it is put into words: the server stores facts, not prose, because a card is read for
/// days in whatever language its reader picked. From `memory_card_text.dart` and upstream's `memory_title.widget.dart`.
public enum MemoryTitle: Hashable, Sendable {
  public enum Season: String, CaseIterable, Sendable { case spring, summer, autumn, winter }
  public enum Theme: String, CaseIterable, Sendable {
    case sunset, beach, food, mountains, snow
    case cityNight = "city_night"
  }

  /// Written by the server: a memory from before facts were stored, or one a user named.
  case text(String)
  case yearsAgo(Int)
  /// A full date, where the place asks for one.
  case date
  /// Nothing more is known.
  case memory
  /// The whole title is a month and its year.
  case month(year: Int, month: Int)
  case favorites(year: Int, month: Int)
  case videoMoments(year: Int, month: Int)
  case season(Season, year: Int)
  case theme(Theme, year: Int)
  case onThisDay(place: String)
  case recentTrip(place: String)
  case tripAnniversary(place: String)
  case happyBirthday(name: String)
  case together(String, String)
  case person(String)
  case personOverYears(String)
  case placeOverYears(String)
  case backInTheDay(year: Int, month: Int)
  case randomDay(CalendarDay)
  case randomPlace(String)
  /// A birthday, with the age on the photo that shows if it is at least one.
  case birthday(name: String, age: Int?)
  case birthdayOfUnknown

  /// The translation, nil where there is none to look up. Years go in as text: as numbers they would be grouped.
  public var key: String? {
    switch self {
    case .text, .date, .month: nil
    case .yearsAgo: "years_ago"
    case .memory: "memory"
    case .favorites: "memory_favorites_throwback_title"
    case .videoMoments: "memory_video_moments_title"
    case .season: "memory_season_recap_title"
    case .theme: "memory_themed_title"
    case .onThisDay: "memory_on_this_day_place_title"
    case .recentTrip: "memory_recent_trip_title"
    case .tripAnniversary: "memory_trip_anniversary_title"
    case .happyBirthday: "memory_birthday_title"
    case .together: "memory_people_together_title"
    case .person: "memory_person_throwback_title"
    case .personOverYears: "memory_person_over_years_title"
    case .placeOverYears: "memory_place_over_years_title"
    case .backInTheDay: "memory_back_in_the_day_title"
    case .randomDay: "memory_random_day_title"
    case .randomPlace: "memory_random_place_title"
    case let .birthday(_, age): age == nil ? "birthday_memory_title" : "birthday_memory_title_with_age"
    case .birthdayOfUnknown: "unknown"
    }
  }
}

// Written out, so that a search for unused strings finds them.
extension MemoryTitle.Season {
  public var key: String {
    switch self {
    case .spring: "memory_season_spring"
    case .summer: "memory_season_summer"
    case .autumn: "memory_season_autumn"
    case .winter: "memory_season_winter"
    }
  }
}

extension MemoryTitle.Theme {
  public var key: String {
    switch self {
    case .sunset: "memory_theme_sunset"
    case .beach: "memory_theme_beach"
    case .food: "memory_theme_food"
    case .mountains: "memory_theme_mountains"
    case .snow: "memory_theme_snow"
    case .cityNight: "memory_theme_city_night"
    }
  }
}

public enum MemoryKind: Hashable, Sendable { case onThisDay, rule, birthday }

/// A memory's payload, whatever a rule put in it.
public struct MemoryFacts: @unchecked Sendable {
  // Parsed JSON, never changed.
  private let json: [String: Any]
  public init(json data: Data) { json = parsedJSON(data) as? [String: Any] ?? [:] }

  private static func number(_ value: Any?) -> Int? {
    // A flag is a number to Foundation, not to a server.
    guard let value = value as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID(), abs(value.doubleValue) < 1e9 else {
      return nil
    }
    return value.intValue
  }

  public var year: Int? { Self.number(json["year"]) }

  /// `photoYear` is the year the photo on screen was taken, where one is.
  public func title(_ kind: MemoryKind, thisYear: Int, photoYear: Int? = nil, prefersDate: Bool = false) -> MemoryTitle {
    switch kind {
    case .onThisDay: prefersDate ? .date : year.map { .yearsAgo(thisYear - $0) } ?? .memory
    case .birthday: birthday(photoYear)
    case .rule: ruleTitle
    }
  }

  private func birthday(_ photoYear: Int?) -> MemoryTitle {
    guard let name = json["personName"] as? String, !name.isEmpty else { return .birthdayOfUnknown }
    guard let year, let photoYear, photoYear - year >= 1 else { return .birthday(name: name, age: nil) }
    return .birthday(name: name, age: photoYear - year)
  }

  private var ruleTitle: MemoryTitle {
    if let title = json["title"] as? String, !title.isEmpty { return .text(title) }
    guard let rule = json["ruleId"] as? String, let facts = json["context"] as? [String: Any] else { return .memory }
    func text(_ key: String) -> String? { facts[key] as? String }
    func month(_ make: (Int, Int) -> MemoryTitle) -> MemoryTitle? {
      guard let year = Self.number(facts["year"]), let month = Self.number(facts["month"]), (1...12).contains(month) else {
        return nil
      }
      return make(year, month)
    }
    let title: MemoryTitle? = switch rule {
    case "birthday": text("personName").map { .happyBirthday(name: $0) }
    case "recent_trip": text("placeLabel").map { .recentTrip(place: $0) }
    case "trip_anniversary": text("placeLabel").map { .tripAnniversary(place: $0) }
    case "month_recap": month { .month(year: $0, month: $1) }
    case "favorites_throwback": month { .favorites(year: $0, month: $1) }
    case "video_moments": month { .videoMoments(year: $0, month: $1) }
    case "season_recap":
        text("season").flatMap(MemoryTitle.Season.init).flatMap { s in
          Self.number(facts["seasonYear"]).map { .season(s, year: $0) }
        }
      case "themed":
        text("theme").flatMap(MemoryTitle.Theme.init).flatMap { t in Self.number(facts["year"]).map { .theme(t, year: $0) } }
    case "on_this_day_place": text("city").map { .onThisDay(place: $0) }
    case "people_together": text("personAName").flatMap { a in text("personBName").map { .together(a, $0) } }
    case "person_throwback": text("personName").map { .person($0) }
    case "person_over_years": text("personName").map { .personOverYears($0) }
    case "place_over_years": text("city").map { .placeOverYears($0) }
    case "back_in_the_day": month { .backInTheDay(year: $0, month: $1) }
    case "random_day":
        month { year, month in
          guard let day = Self.number(facts["day"]), day >= 1, day <= CalendarDay.lastDay(year: year, month: month).day else { return .memory }
          return .randomDay(CalendarDay(year: year, month: month, day: day))
        }
    case "random_place": text("city").map { .randomPlace($0) }
    // A rule of a newer server, or one whose facts are not all there.
    default: nil
    }
    return title ?? .memory
  }
}
