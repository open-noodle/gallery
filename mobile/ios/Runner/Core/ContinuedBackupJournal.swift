import Foundation

/// Gallery: a record, kept on the phone, of how each continued backup ended. When iOS suspends or kills the app, the
/// last log lines never reach the app's log, so the reason a run ended would otherwise be lost. Dart takes the record
/// with takeEndedRuns() the next time the app opens and writes it to the log.
enum ContinuedBackupJournal {
  private static let entriesKey = "gallery.continuedBackup.journal"
  private static let openRunKey = "gallery.continuedBackup.openRun"
  private static let lastProgressKey = "gallery.continuedBackup.lastProgress"
  private static let maxEntries = 40
  private static let progressInterval: TimeInterval = 30

  private static var defaults: UserDefaults { .standard }
  private static var lastProgressWrite = Date.distantPast
  private static let formatter: DateFormatter = {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "en_US_POSIX")
    formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
    return formatter
  }()

  private static func now() -> String { formatter.string(from: Date()) }

  static func record(_ event: String) {
    var entries = defaults.stringArray(forKey: entriesKey) ?? []
    entries.append("\(now()) \(event)")
    defaults.set(Array(entries.suffix(maxEntries)), forKey: entriesKey)
  }

  static func runStarted() {
    closeUnfinishedRun()
    lastProgressWrite = .distantPast
    defaults.removeObject(forKey: lastProgressKey)
    defaults.set(now(), forKey: openRunKey)
    record("run started")
  }

  /// Throttled: the progress bar moves every 2 seconds
  static func progress(_ subtitle: String) {
    let date = Date()
    guard date.timeIntervalSince(lastProgressWrite) >= progressInterval else {
      return
    }
    lastProgressWrite = date
    defaults.set("\(formatter.string(from: date)) \(subtitle)", forKey: lastProgressKey)
  }

  static func runEnded(_ how: String) {
    guard let startedAt = defaults.string(forKey: openRunKey) else {
      return
    }
    record("run that started \(startedAt) ended: \(how); last progress \(lastProgress())")
    defaults.removeObject(forKey: openRunKey)
  }

  /// Everything recorded since the last call. A run still marked open while none is running ended without notice.
  static func take(running: Bool) -> [String] {
    if !running {
      closeUnfinishedRun()
    }
    let entries = defaults.stringArray(forKey: entriesKey) ?? []
    defaults.removeObject(forKey: entriesKey)
    return entries
  }

  private static func closeUnfinishedRun() {
    guard let startedAt = defaults.string(forKey: openRunKey) else {
      return
    }
    record(
      "run that started \(startedAt) ended without notice (the app was suspended or killed before the task ended); "
        + "last progress \(lastProgress())"
    )
    defaults.removeObject(forKey: openRunKey)
  }

  private static func lastProgress() -> String {
    defaults.string(forKey: lastProgressKey) ?? "none"
  }
}
