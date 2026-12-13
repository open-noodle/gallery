import CoreModel
import CoreREST
import Foundation
import GalleryStrings

/// Cleanup's words, from the web's and Flutter's keys. Sizes and years go in as text: a year is never "2,019", and a size is
/// the server's units (`libraryCleanupMessage`).
struct CleanupWords: Sendable {
  let tr: Strings

  init(_ tr: Strings) { self.tr = tr }

  private var locale: Locale { tr.locale.locale }

  func size(_ bytes: Int64) -> String { formatBytes(bytes) }

  func queue(_ queue: CleanupQueue) -> String {
    switch queue {
    case .rewind: tr(S.cleanup_rewind)
    case .spaceHogs: tr(S.cleanup_queue_space_hogs)
    case .bursts: tr(S.cleanup_queue_bursts)
    case .screenshots: tr(S.cleanup_queue_screenshots)
    case .blurry: tr(S.cleanup_queue_blurry)
    case .duplicates: tr(S.cleanup_queue_duplicates)
    }
  }

  /// "3 files", "up to 7", "2 groups", "12 so far" (`libraryCleanupCountLabel`).
  func count(_ queue: CleanupQueue, _ count: CleanupCount) -> String {
    switch queue {
    case .spaceHogs: tr(S.cleanup_queue_count_files, ["count": .number(count.count)])
    case .bursts: tr(S.cleanup_up_to_count, ["count": .text(number(count.count))])
    case .duplicates: tr(S.cleanup_queue_count_groups, ["count": .number(count.count)])
    default: count.isAnalysing ? tr(S.cleanup_queue_count_so_far, ["count": .text(number(count.count))]) : number(count.count)
    }
  }

  func number(_ n: Int) -> String { n.formatted(.number.locale(locale)) }

  /// "29 Oct": a date across all years, so without one.
  func monthDay(_ monthDay: Int, long: Bool = false) -> String {
    let formatter = DateFormatter()
    formatter.locale = locale
    formatter.setLocalizedDateFormatFromTemplate(long ? "MMMMd" : "MMMd")
    return formatter.string(from: Self.date(monthDay))
  }

  func month(_ month: Int) -> String {
    let formatter = DateFormatter()
    formatter.locale = locale
    formatter.setLocalizedDateFormatFromTemplate("MMMM")
    return formatter.string(from: Self.date(month * 100 + 1))
  }

  /// Noon of that day in a leap year, so the 29th of February is a day and no zone moves it.
  static func date(_ monthDay: Int, year: Int = 2000) -> Date {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
    let parts = DateComponents(year: year, month: max(1, min(12, monthDay / 100)), day: max(1, monthDay % 100), hour: 12)
    return calendar.date(from: parts) ?? Date(timeIntervalSince1970: 0)
  }

  func yearsAgo(_ year: Int, today: CalendarDay) -> String {
    tr(S.cleanup_years_ago, ["count": .number(max(today.year - year, 0))])
  }

  /// "2019 · 7 years ago"
  func yearLine(_ year: Int, today: CalendarDay) -> String { "\(year) · \(yearsAgo(year, today: today))" }

  /// "29 Oct · 16 of 42"
  func title(_ what: String, index: Int, total: Int) -> String {
    tr(S.cleanup_session_title, ["what": .text(what), "index": .text(number(index)), "total": .text(number(total))])
  }

  /// The card's line under the date: city and time, and a screenshot's shape.
  func taken(_ asset: CleanupAsset) -> (date: String, time: String?) {
    guard let date = Self.wallClock(asset.localDateTime) else { return (asset.localDateTime, nil) }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
    let day = date.formatted(Date.FormatStyle(date: .long, time: .omitted, locale: locale, calendar: calendar,
      timeZone: calendar.timeZone))
    let time = date.formatted(Date.FormatStyle(date: .omitted, time: .shortened, locale: locale, calendar: calendar,
      timeZone: calendar.timeZone))
    return (day, time)
  }

  /// The server's wall-clock time ("2019-10-29T10:00:00.000Z" means 10:00 where it was taken). Parsed by hand: Foundation's
  /// calendar is Julian before 1582 (README.md, "Platform pitfalls").
  static func wallClock(_ text: String) -> Date? {
    let digits = text.split { !$0.isNumber }.prefix(5).compactMap { Int($0) }
    guard digits.count >= 3 else { return nil }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
    return calendar.date(from: DateComponents(
      year: digits[0], month: digits[1], day: digits[2], hour: digits.count > 3 ? digits[3] : 0,
      minute: digits.count > 4 ? digits[4] : 0))
  }

  static func day(_ asset: CleanupAsset) -> CalendarDay? {
    let digits = asset.localDateTime.split { !$0.isNumber }.prefix(3).compactMap { Int($0) }
    return digits.count == 3 ? CalendarDay(year: digits[0], month: digits[1], day: digits[2]) : nil
  }

  func reason(_ reason: CleanupBlurReason?) -> String? {
    switch reason {
    case .blurry: tr(S.cleanup_reason_blurry)
    case .dark: tr(S.cleanup_reason_dark)
    case .bright: tr(S.cleanup_reason_bright)
    case .all, nil: nil
    }
  }

  func duration(_ seconds: Double) -> String {
    let whole = Int(seconds.rounded(.down))
    return whole >= 3600
      ? String(format: "%d:%02d:%02d", whole / 3600, whole / 60 % 60, whole % 60)
      : String(format: "%d:%02d", whole / 60, whole % 60)
  }

  // MARK: Applying

  /// The words of a series' one button (`series_card.dart`).
  func outcome(_ outcome: CleanupOutcome) -> String {
    switch outcome.kind {
    case .keepTrash:
      tr(S.cleanup_series_apply_keep_trash, ["keep": .text(number(outcome.keep)), "trash": .text(number(outcome.trash))])
    case .keepAll: tr(S.cleanup_series_apply_keep_all, ["count": .text(number(outcome.keep))])
    case .trashAll: tr(S.cleanup_series_apply_trash_all, ["count": .text(number(outcome.trash))])
    case .stack: tr(S.cleanup_series_apply_stack, ["count": .text(number(outcome.keep))])
    case .dismiss: tr(S.cleanup_series_not_duplicates)
    case .refused: tr(S.cleanup_series_keep_one_copy)
    }
  }

  /// What a failed apply says: how much went through, or that nothing did.
  func failure(_ applied: CleanupApplied) -> String {
    switch applied.status {
    case .lookupFailed: return tr(S.cleanup_trash_check_failed)
    case .failed:
      let through = applied.ids.count
      return through > 0 ? tr(S.cleanup_apply_partly_failed, ["count": .number(through)]) : tr(S.cleanup_apply_failed)
    case .applied, .cancelled: return ""
    }
  }

  /// "Trashed 3 assets", or for good with the trash off; and the skipped ones.
  func applied(_ applied: CleanupApplied, trashEnabled: Bool, duplicates: Bool = false) -> String {
    var parts: [String] = []
    let trashed = applied.trashed.count
    if trashed > 0 {
      if duplicates, trashEnabled {
        parts.append(tr(S.cleanup_duplicates_trashed_toast, ["count": .number(trashed)]))
      } else {
        parts.append(tr(trashEnabled ? S.assets_trashed_count : S.permanently_deleted_assets_count, ["count": .number(trashed)]))
      }
    }
    if !applied.skipped.isEmpty { parts.append(tr(S.cleanup_skipped_count, ["count": .number(applied.skipped.count)])) }
    return parts.joined(separator: " ")
  }

  /// The confirmation before trashing (`cleanup_trash_confirm.dart`): nil when there is nothing to ask.
  func confirmation(_ check: CleanupTrashCheck) -> (title: String?, message: String, button: String)? {
    guard check.needsConfirmation else { return nil }
    var sentences: [String] = []
    if !check.trashEnabled { sentences.append(tr(S.cleanup_permanent_delete_prompt, ["count": .number(check.trashCount)])) }
    if check.inSpaces > 0 {
      sentences.append(
        tr(check.trashEnabled ? S.cleanup_space_warning : S.cleanup_permanent_delete_space_warning, ["count": .number(check.inSpaces)]))
    }
    if check.external > 0 { sentences.append(tr(S.cleanup_external_library_warning, ["count": .number(check.external)])) }
    let forGood = tr(S.permanently_delete)
    return (check.trashEnabled ? nil : forGood, sentences.joined(separator: " "), check.trashEnabled ? tr(S.trash) : forGood)
  }
}
