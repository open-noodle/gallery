import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// The words of people pages, in one language.
struct PeopleText {
  let strings: Strings

  func age(_ age: PersonAge) -> String {
    switch age {
    case let .months(n): strings(S.person_age_months, ["months": .number(n)])
    case let .yearAndMonths(n): strings(S.person_age_year_months, ["months": .number(n)])
    case let .years(n): strings(S.person_age_years, ["years": .number(n)])
    }
  }

  func day(_ day: BirthDay) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let date = calendar.date(from: DateComponents(year: day.year, month: day.month, day: day.day)) ?? .distantPast
    var style = Date.FormatStyle(date: .abbreviated, time: .omitted, locale: strings.locale.locale, timeZone: .gmt)
    style.calendar = calendar
    return date.formatted(style)
  }

  /// The day, and how old they are now, unless they are not born yet.
  func birthday(_ birth: BirthDay, today: BirthDay) -> String {
    guard let age = ageAt(birth, on: today) else { return day(birth) }
    return "\(day(birth)) (\(self.age(age)))"
  }

  /// What a person without a name is called aloud.
  func label(_ p: Person) -> String {
    if p.hasName { return p.name }
    return strings(p.isPet ? S.pet : S.cmdk_unnamed_person)
  }

  /// Whose the list is, where it is not the server's of now. A space's people as synced are the space's, by its rules: they say
  /// only that the server cannot be asked.
  func stale(_ list: PeopleList, filter: PeopleFilter, space: RemoteId? = nil) -> String? {
    if space != nil, list.origin == .device { return list.isStale ? strings(S.offline) : nil }
    guard list.isStale || list.origin == .device else { return nil }
    if list.origin == .device { return strings(filter == .all ? S.people_offline_own : S.people_offline_unfiltered) }
    let at = Date(timeIntervalSince1970: Double(list.readAt ?? 0) / 1000)
    let date = at.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, locale: strings.locale.locale))
    return strings(S.people_offline_since, ["date": .text(date)])
  }

  /// Why it was not done. The server says no more than that: it has the same words for everything it refuses.
  func failure(_ error: AppError, _ what: StringKey) -> String {
    switch error {
    case .offline, .unreachable, .localNetworkNotAllowed, .unverifiedNetwork: strings(S.people_server_unreachable)
    case .gone, .forbidden, .unsupported: strings(S.person_unavailable_description)
    default: strings(what)
    }
  }

  /// Why nothing was merged, in the web's words.
  func refusal(_ why: MergeRefusal) -> String {
    switch why {
    case .acrossOwners: strings(S.merge_people_across_owners_blocked)
    case .notAccessible: strings(S.merge_error_not_accessible)
    case .conflict: strings(S.merge_error_conflict)
    case .other: strings(S.cannot_merge_people)
    }
  }

  static func isAway(_ error: AppError?) -> Bool {
    switch error {
    case .offline, .unreachable, .localNetworkNotAllowed, .unverifiedNetwork: true
    default: false
    }
  }
}

/// Today, as a day of this device's calendar.
func today(_ now: Int64) -> BirthDay {
  let c = Calendar.current.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(now) / 1000))
  return BirthDay(year: c.year ?? 1970, month: c.month ?? 1, day: c.day ?? 1)
}

/// The day a photo was taken, on its own clock, for the age of who is on it.
public func dayOf(wallMillis: Int64) -> BirthDay {
  var calendar = Calendar(identifier: .gregorian)
  calendar.timeZone = .gmt
  let c = calendar.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(wallMillis) / 1000))
  return BirthDay(year: c.year ?? 1970, month: c.month ?? 1, day: c.day ?? 1)
}
