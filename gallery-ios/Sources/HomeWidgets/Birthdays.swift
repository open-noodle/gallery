import CoreModel
import Foundation

/// Somebody whose birthday is up to 30 days ahead, as a Birthdays widget lists them.
public struct BirthdayRow: Hashable, Sendable {
  public enum When: String, Hashable, Sendable { case today, tomorrow }

  public var identity: String
  public var name: String
  /// "Mia turns 4", or "Mia's birthday" without an age.
  public var title: WidgetSaying
  /// The start of the day it falls on.
  public var day: Date
  /// Today's or tomorrow's; nil further ahead.
  public var when: When?
  public var face: String?
  /// The Space they are of, except in a widget set to that Space.
  public var spaceName: String?
  public var isPet: Bool
  /// Their page.
  public var link: ShelfLink
  /// Days from today, and the age it brings: for the lock screen's line.
  var days: Int
  var age: Int?
}

public struct BirthdaysPlan: Hashable, Sendable {
  public var message: WidgetMessage?
  /// Nobody's birthday is today or tomorrow.
  public var quiet = false
  /// "Today", "Tomorrow" or "Birthdays".
  public var header: WidgetSaying?
  /// "None today or tomorrow", "No birthdays in the next 30 days", or on the lock screen the first birthday.
  public var title: WidgetSaying?
  /// Large: "Next 30 days".
  public var subtitle: WidgetSaying?
  /// "and Tom tomorrow", "and 2 more", "Next: Ana, 22 Dec".
  public var detail: WidgetSaying?
  /// Medium: the start of today, said top-right.
  public var today: Date?
  public var rows: [BirthdayRow] = []
  /// Medium: those of today and tomorrow past its two rows.
  public var more: WidgetSaying?
  /// The lock screen's line above the clock.
  public var inline: WidgetSaying?
  /// The People page.
  public var link: ShelfLink?
  /// The next local midnight, when another day is shown.
  public var next: Date?
  public var reload: WidgetTimelinePlan.Reload
  public var wish: WidgetSource?
  /// Raised on a day with a birthday today, so that a Smart Stack puts it forward.
  public var relevance: Float?

  public init(message: WidgetMessage? = nil, reload: WidgetTimelinePlan.Reload, wish: WidgetSource? = nil) {
    self.message = message
    self.reload = reload
    self.wish = wish
  }
}

extension ShelfLink {
  public static let people = ShelfLink(path: "people")
}

extension WidgetPlanner {
  /// Birthdays up to this many days ahead are shown: today is day 0, so the window holds 31 days.
  public static let birthdaysWindow = 30

  /// Whose birthday is today or tomorrow, else who is next (`specs/2026-12-15-native-widgets-design.md`, "7. Birthdays"; the shared
  /// cases are `fixtures/widgets/birthdays.json`'s). Unset is everyone; any other source is not found, never everyone.
  public static func birthdays(
    _ source: WidgetSource?, family: String, shelf contents: ShelfContents, now: Date, calendar: Calendar
  ) -> BirthdaysPlan {
    let retry = WidgetTimelinePlan.Reload.after(now.addingTimeInterval(Self.retry))
    let source = source ?? .birthdays(nil)
    guard case let .birthdays(whose) = source else { return BirthdaysPlan(message: .birthdaysMissing, reload: retry) }
    let shelf: Shelf
    switch contents {
    case .signedOut: return BirthdaysPlan(message: .signedOut, reload: .never)
    case .waiting: return BirthdaysPlan(message: .birthdaysWaiting, reload: .never, wish: source)
    case let .ready(ready): shelf = ready
    }
    // Favourites are of everyone's list; a Space has its own, while the viewer is still in it.
    let list: String
    switch whose {
    case nil, .favorites?: list = WidgetSource.birthdays(nil).identity
    case let .space(id)?:
      guard shelf.collection(.space(id)) != nil else { return BirthdaysPlan(message: .spaceMissing, reload: retry) }
      list = source.identity
    }
    guard let people = shelf.birthdays[list] else { return BirthdaysPlan(message: .birthdaysWaiting, reload: .never, wish: source) }
    let inSpace: Bool = if case .space? = whose { true } else { false }
    var rows: [BirthdayRow] = []
    for one in people where whose != .favorites || one.isFavorite == true {
      guard let birthday = PersonBirthday.next(one.birthDate, now: now, calendar: calendar), birthday.days <= birthdaysWindow,
            let link = ShelfLink.person(WidgetSource(identity: one.identity)) else { continue }
      rows.append(BirthdayRow(
        identity: one.identity, name: one.name, title: birthdayTitle(birthday, name: one.name), day: birthday.date,
        when: birthday.days == 0 ? .today : birthday.days == 1 ? .tomorrow : nil, face: one.face, spaceName: inSpace ? nil : one.spaceName,
        isPet: one.isPet == true, link: link, days: birthday.days, age: birthday.age
      ))
    }
    rows.sort { a, b in
      if a.days != b.days { return a.days < b.days }
      let (x, y) = (a.name.lowercased(), b.name.lowercased())
      return x != y ? x < y : a.identity < b.identity
    }
    let soon = rows.filter { $0.when != nil }
    let today = calendar.startOfDay(for: now)
    var plan = BirthdaysPlan(reload: retry, wish: source)
    plan.link = .people
    // Each local midnight shows another day.
    if let midnight = calendar.date(byAdding: .day, value: 1, to: today) {
      plan.next = midnight
      plan.reload = .after(midnight)
    }
    plan.quiet = soon.isEmpty
    if soon.contains(where: { $0.when == .today }) { plan.relevance = 1 }
    let title = WidgetSaying("widget_birthdays_title")
    // "Next: Ana, 22 Dec", or nobody within the window.
    let next = rows.first.map { WidgetSaying("widget_birthdays_next", ["name": .text($0.name), "date": .date(millis($0.day))]) }
      ?? WidgetSaying("widget_birthdays_none")
    switch family {
    case "systemSmall":
      if let first = soon.first {
        plan.header = WidgetSaying(first.when == .today ? "widget_birthdays_today" : "widget_birthdays_tomorrow")
        plan.rows = [first]
        plan.detail = also(soon.dropFirst())
      } else {
        plan.header = title
        if rows.isEmpty {
          plan.title = WidgetSaying("widget_birthdays_none")
        } else {
          plan.title = WidgetSaying("widget_birthdays_none_soon")
          plan.detail = next
        }
      }
    case "systemMedium":
      plan.header = title
      plan.today = today
      if !soon.isEmpty {
        plan.rows = Array(soon.prefix(2))
        if soon.count > 2 { plan.more = WidgetSaying("widget_birthdays_and_more", ["count": .number(soon.count - 2)]) }
      } else if rows.isEmpty {
        plan.title = WidgetSaying("widget_birthdays_none")
      } else {
        plan.title = WidgetSaying("widget_birthdays_none_soon")
        plan.rows = Array(rows.prefix(2))
      }
    case "systemLarge", "systemExtraLarge":
      plan.header = title
      plan.subtitle = WidgetSaying("widget_birthdays_next_30_days")
      if rows.isEmpty { plan.title = WidgetSaying("widget_birthdays_none") } else { plan.rows = Array(rows.prefix(birthdayRows)) }
    case "accessoryRectangular":
      plan.header = title
      if let first = soon.first {
        plan.title = lockLine(first)
        plan.detail = also(soon.dropFirst())
      } else if rows.isEmpty {
        plan.title = WidgetSaying("widget_birthdays_none")
      } else {
        plan.title = WidgetSaying("widget_birthdays_none_soon")
        plan.detail = next
      }
    case "accessoryInline":
      plan.inline = soon.first.map(lockLine) ?? next
    default:
      break
    }
    return plan
  }

  /// Rows of the large widget.
  public static let birthdayRows = 6

  /// "and Tom tomorrow", "and Ana today", or "and 2 more".
  private static func also(_ others: ArraySlice<BirthdayRow>) -> WidgetSaying? {
    guard let first = others.first else { return nil }
    guard others.count == 1 else { return WidgetSaying("widget_birthdays_and_more", ["count": .number(others.count)]) }
    return WidgetSaying(first.when == .today ? "widget_birthdays_and_today" : "widget_birthdays_and_tomorrow", ["name": .text(first.name)])
  }

  /// "Mia turns 4 today", or "Mia's birthday tomorrow" without an age.
  private static func lockLine(_ row: BirthdayRow) -> WidgetSaying {
    let day = row.when == .today ? "today" : "tomorrow"
    guard let age = row.age else { return WidgetSaying("widget_birthdays_birthday_\(day)", ["name": .text(row.name)]) }
    return WidgetSaying("widget_birthdays_turns_\(day)", ["name": .text(row.name), "age": .number(age)])
  }
}
