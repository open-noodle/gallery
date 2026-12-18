import CoreModel
import Foundation
import GalleryStrings
import HomeWidgets
import Synchronization
import SwiftUI

/// What a widget says, in the language the app speaks: the app's own strings, with their plural forms, and a time said
/// relative to now as the system says it, kept current without a reload.
enum Said {
  private static let kept = Mutex<(tag: String, strings: Strings)?>(nil)

  /// The app's language as it last wrote it, else the first of the phone's the app has.
  static var strings: Strings {
    let catalog = StringCatalog.shared
    let tag = Shelves.folder?.language() ?? AppLocale.choose(Locale.preferredLanguages, from: catalog.locales).tag
    if let kept = kept.withLock({ $0 }), kept.tag == tag { return kept.strings }
    let strings = catalog.strings(AppLocale(tag))
    kept.withLock { $0 = (tag, strings) }
    return strings
  }

  /// Stands for the time while the text is said: a private-use character no translation has.
  private static let marker = "\u{E0F0}"

  /// Said at `now`, the entry's date: a timeline has an entry an hour, so a time said relative to it stays near.
  static func text(_ saying: WidgetSaying, now: Date) -> String {
    let (words, time, day) = split(saying)
    if let day { return words.replacingOccurrences(of: dayMarker, with: name(day, now: now)) }
    guard let time else { return words }
    let formatter = RelativeDateTimeFormatter()
    formatter.locale = Shelves.locale
    formatter.dateTimeStyle = .named
    formatter.unitsStyle = .short
    return words.replacingOccurrences(of: marker, with: formatter.localizedString(for: min(time, now), relativeTo: now))
  }

  /// Stands for a day while the text is said.
  private static let dayMarker = "\u{E0F1}"

  /// Today, yesterday, a weekday within the week, else the date (`WidgetDay`), in the app's language.
  static func name(_ at: Int64, now: Date) -> String {
    let locale = Shelves.locale
    var calendar = Calendar.autoupdatingCurrent
    calendar.locale = locale
    let relative = RelativeDateTimeFormatter()
    relative.locale = locale
    relative.dateTimeStyle = .named
    switch WidgetDay.name(at, now: now, calendar: calendar) {
    case .today: return relative.localizedString(from: DateComponents(day: 0))
    case .yesterday: return relative.localizedString(from: DateComponents(day: -1))
    case let .weekday(date): return date.formatted(Date.FormatStyle(locale: locale, calendar: calendar).weekday(.wide))
    case let .date(date): return date.formatted(Date.FormatStyle(locale: locale, calendar: calendar).day().month(.abbreviated))
    }
  }

  /// The start of a day as its day and abbreviated month, "22 Dec"; with `weekday`, "Tue 22 Dec".
  static func date(_ at: Int64, weekday: Bool = false) -> String {
    var calendar = Calendar.autoupdatingCurrent
    calendar.locale = Shelves.locale
    let date = Date(timeIntervalSince1970: Double(at) / 1000)
    let style = Date.FormatStyle(locale: Shelves.locale, calendar: calendar).day().month(.abbreviated)
    return date.formatted(weekday ? style.weekday(.abbreviated) : style)
  }

  private static func split(_ saying: WidgetSaying) -> (String, Date?, Int64?) {
    if let said = saying.said { return (said, nil, nil) }
    guard let name = saying.key, let key = S.named(name) else { return (saying.key ?? "", nil, nil) }
    var time: Date?, day: Int64?
    let arguments = saying.arguments.mapValues { value -> Argument in
      switch value {
      case let .number(n): return .number(n)
      case let .text(t): return .text(t)
      case let .time(at):
        time = Date(timeIntervalSince1970: Double(at) / 1000)
        return .text(marker)
      case let .day(at):
        day = at
        return .text(dayMarker)
      case let .weekday(at):
        var calendar = Calendar.autoupdatingCurrent
        calendar.locale = Shelves.locale
        let date = Date(timeIntervalSince1970: Double(at) / 1000)
        return .text(date.formatted(Date.FormatStyle(locale: Shelves.locale, calendar: calendar).weekday(.wide)))
      case let .date(at): return .text(Self.date(at))
      case let .bytes(n): return .text(formatBytes(n))
      }
    }
    return (strings.text(key, arguments), time, day)
  }
}

extension EnvironmentValues {
  /// The date of the entry drawn.
  @Entry var widgetNow = Date()
}

/// A widget's text, said at its entry's date.
struct SaidText: View {
  let saying: WidgetSaying
  @Environment(\.widgetNow) private var now

  init(_ saying: WidgetSaying) { self.saying = saying }

  var body: some View { Text(verbatim: Said.text(saying, now: now)) }
}
