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
    let (words, time) = split(saying)
    guard let time else { return words }
    let formatter = RelativeDateTimeFormatter()
    formatter.locale = Shelves.locale
    formatter.dateTimeStyle = .named
    formatter.unitsStyle = .short
    return words.replacingOccurrences(of: marker, with: formatter.localizedString(for: min(time, now), relativeTo: now))
  }

  private static func split(_ saying: WidgetSaying) -> (String, Date?) {
    if let said = saying.said { return (said, nil) }
    guard let name = saying.key, let key = S.named(name) else { return (saying.key ?? "", nil) }
    var time: Date?
    let arguments = saying.arguments.mapValues { value -> Argument in
      switch value {
      case let .number(n): return .number(n)
      case let .text(t): return .text(t)
      case let .time(at):
        time = Date(timeIntervalSince1970: Double(at) / 1000)
        return .text(marker)
      }
    }
    return (strings.text(key, arguments), time)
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
