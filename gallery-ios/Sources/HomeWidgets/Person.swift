import CoreGraphics
import CoreModel
import Foundation

/// What the person widget says of a birthday that is close: small, a title and when; medium, one line.
public struct PersonBirthdayText: Hashable, Sendable {
  /// "Mia turns 4", or "Mia's birthday" without an age.
  public var title: WidgetSaying?
  /// "on Saturday", "today", "tomorrow".
  public var when: WidgetSaying?
  /// "Turns 4 on Saturday".
  public var line: WidgetSaying?
}

public struct PersonPlan: Hashable, Sendable {
  public var message: WidgetMessage?
  public var name = ""
  /// The person, in their Space for somebody of a Space.
  public var link: ShelfLink?
  /// Their face's picture in the shelf's folder.
  public var face: String?
  /// Small, without a birthday: a photo of them, drawn blurred behind the face.
  public var backdrop: ShelfPhoto?
  /// Medium: their newest, two.
  public var photos: [ShelfPhoto] = []
  public var countText: WidgetSaying?
  /// Medium: photos of them added this week, when there are any.
  public var newText: WidgetSaying?
  public var birthday: PersonBirthdayText?
  /// The next local midnight, while a birthday is up to a week ahead: what is shown changes then, so the timeline has an entry there.
  public var next: Date?
  public var reload: WidgetTimelinePlan.Reload
  public var wish: WidgetSource?

  public init(message: WidgetMessage? = nil, reload: WidgetTimelinePlan.Reload, wish: WidgetSource? = nil) {
    self.message = message
    self.reload = reload
    self.wish = wish
  }
}

/// The next birthday from a birth date (`yyyy-MM-dd`, or `--MM-dd` without a year), by the local calendar's days.
public struct PersonBirthday: Hashable, Sendable {
  /// The start of the day it falls on.
  public var date: Date
  /// Days from today: 0 is today.
  public var days: Int
  /// The age it brings; nil without a birth year.
  public var age: Int?

  /// From six days ahead to the day itself, so that a weekday names one day only.
  public var isClose: Bool { days <= 6 }

  /// Nil for a birth date that is not one, or one not yet a year past (a birth today is no birthday). 29 February falls on 28
  /// February in a year that is not a leap year.
  public static func next(_ birthDate: String, now: Date, calendar: Calendar) -> PersonBirthday? {
    let parts = birthDate.split(separator: "-", omittingEmptySubsequences: false)
    let year: Int?, month: Int, day: Int
    switch parts.count {
    case 3:
      guard parts[0].count == 4, let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]) else { return nil }
      (year, month, day) = (y, m, d)
    // `--MM-dd`: no year.
    case 4 where parts[0].isEmpty && parts[1].isEmpty:
      guard let m = Int(parts[2]), let d = Int(parts[3]) else { return nil }
      (year, month, day) = (nil, m, d)
    default: return nil
    }
    guard (1...12).contains(month), (1...Self.days(in: month, leap: true)).contains(day) else { return nil }
    if let year, day > Self.days(in: month, leap: Self.isLeap(year)) { return nil }
    let today = calendar.startOfDay(for: now)
    let thisYear = calendar.component(.year, from: today)
    for at in [thisYear, thisYear + 1] {
      // 29 February in a year without one: the 28th.
      let falls = min(day, Self.days(in: month, leap: Self.isLeap(at)))
      guard let date = calendar.date(from: DateComponents(year: at, month: month, day: falls)), date >= today else { continue }
      let days = calendar.dateComponents([.day], from: today, to: date).day ?? 0
      guard let year else { return PersonBirthday(date: date, days: days, age: nil) }
      // Not yet a year past: a birth (or a date ahead) is no birthday.
      guard at - year >= 1 else { return nil }
      return PersonBirthday(date: date, days: days, age: at - year)
    }
    return nil
  }

  static func isLeap(_ year: Int) -> Bool { year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) }

  static func days(in month: Int, leap: Bool) -> Int {
    switch month {
    case 2: leap ? 29 : 28
    case 4, 6, 9, 11: 30
    default: 31
    }
  }
}

extension WidgetPlanner {
  /// The person widget's content is looked at again after this when no birthday is close.
  public static let personReload: TimeInterval = 6 * 60 * 60

  /// Somebody's face, name and photos, and their birthday when it is close (`specs/2026-12-15-native-widgets-design.md`, "6.
  /// Person"; the shared cases are `fixtures/widgets/person.json`'s). Any other source is not found, never someone else.
  public static func person(_ source: WidgetSource?, family: String, shelf contents: ShelfContents, now: Date, calendar: Calendar) -> PersonPlan {
    let retry = WidgetTimelinePlan.Reload.after(now.addingTimeInterval(Self.retry))
    guard let source, let link = ShelfLink.person(source) else { return PersonPlan(message: .personMissing, reload: retry) }
    let shelf: Shelf
    switch contents {
    case .signedOut: return PersonPlan(message: .signedOut, reload: .never)
    case .waiting: return PersonPlan(message: .waiting, reload: .never, wish: source)
    case let .ready(ready): shelf = ready
    }
    guard let collection = shelf.collection(source), collection.family == .person else {
      return PersonPlan(message: .personMissing, reload: retry)
    }
    guard let facts = shelf.facts[source.identity], let recent = facts.recent else {
      return PersonPlan(message: .waiting, reload: .never, wish: source)
    }
    guard !recent.isEmpty else { return PersonPlan(message: .personEmpty, reload: retry, wish: source) }
    let isSmall = HomeWidgetSize(family: family) == .small
    var plan = PersonPlan(reload: .after(now.addingTimeInterval(personReload)), wish: source)
    plan.name = facts.name ?? collection.name
    plan.link = link
    plan.face = facts.face
    let birthday = facts.birthDate.flatMap { PersonBirthday.next($0, now: now, calendar: calendar) }
    // From a week ahead, the next midnight shows another day: the timeline has an entry there.
    if let birthday, birthday.days <= 7, let midnight = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: now)) {
      plan.next = midnight
      plan.reload = .after(midnight)
    }
    let close = birthday.flatMap { $0.isClose ? $0 : nil }
    let count = facts.count.map { WidgetSaying("widget_mosaic_photos", ["count": .number($0)]) }
    if isSmall {
      if let close {
        plan.birthday = PersonBirthdayText(title: Self.birthdayTitle(close, name: plan.name), when: Self.birthdayWhen(close))
      } else {
        plan.backdrop = recent.first
        plan.countText = count
      }
    } else {
      plan.photos = Array(recent.prefix(2))
      if let close {
        plan.birthday = PersonBirthdayText(line: Self.birthdayLine(close))
      } else {
        plan.countText = count
      }
      if let added = facts.addedThisWeek, added > 0 {
        plan.newText = WidgetSaying("widget_person_new_this_week", ["count": .number(added)])
      }
    }
    return plan
  }

  /// "Mia turns 4", or "Mia's birthday".
  static func birthdayTitle(_ birthday: PersonBirthday, name: String) -> WidgetSaying {
    guard let age = birthday.age else { return WidgetSaying("birthday_memory_title", ["name": .text(name)]) }
    return WidgetSaying("widget_person_turns", ["name": .text(name), "age": .number(age)])
  }

  /// "today", "tomorrow", "on Saturday".
  static func birthdayWhen(_ birthday: PersonBirthday) -> WidgetSaying {
    switch birthday.days {
    case 0: WidgetSaying("widget_person_today")
    case 1: WidgetSaying("widget_person_tomorrow")
    default: WidgetSaying("widget_person_on_day", ["day": .weekday(Self.millis(birthday.date))])
    }
  }

  /// "Turns 4 on Saturday", or "Birthday on Saturday" without an age.
  static func birthdayLine(_ birthday: PersonBirthday) -> WidgetSaying {
    let day = WidgetSaying.Argument.weekday(Self.millis(birthday.date))
    guard let age = birthday.age else {
      switch birthday.days {
      case 0: return WidgetSaying("widget_person_birthday_today")
      case 1: return WidgetSaying("widget_person_birthday_tomorrow")
      default: return WidgetSaying("widget_person_birthday_on", ["day": day])
      }
    }
    switch birthday.days {
    case 0: return WidgetSaying("widget_person_turns_today", ["age": .number(age)])
    case 1: return WidgetSaying("widget_person_turns_tomorrow", ["age": .number(age)])
    default: return WidgetSaying("widget_person_turns_on", ["age": .number(age), "day": day])
    }
  }

  static func millis(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded()) }
}

extension ShelfLink {
  /// A person's page; somebody of a Space opens in it.
  public static func person(_ source: WidgetSource) -> ShelfLink? {
    switch source {
    case let .person(id): ShelfLink(path: "people?id=\(id)")
    case let .spacePerson(space, person): ShelfLink(path: "people?id=\(person)&space=\(space)")
    default: nil
    }
  }
}
