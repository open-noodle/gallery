import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// The words of the details and of the title, in one language.
struct DetailsText: Sendable {
  let strings: Strings
  let locale: Locale

  init(_ strings: Strings, locale: Locale? = nil) {
    self.strings = strings
    self.locale = locale ?? Self.withTheDevicesClock(strings.locale.locale)
  }

  /// The app's language, with the region's clock.
  private static func withTheDevicesClock(_ l: Locale) -> Locale {
    var c = Locale.Components(locale: l)
    c.hourCycle = Locale.autoupdatingCurrent.hourCycle
    return Locale(components: c)
  }

  static let separator = "  ·  "

  // MARK: when

  struct Moment: Equatable {
    /// The wall clock where it was taken, as if it were UTC.
    let wall: Date
    let offset: Int
  }

  /// When a photo was taken, there. The file's own time in the zone it names, else the instant in the zone of the viewer
  /// (`timezone.dart`).
  static func moment(_ row: ViewerRow, _ facts: PhotoDetails?, here: TimeZone = .current) -> Moment {
    func at(_ millis: Int64, _ offset: (Date) -> Int) -> Moment {
      let instant = Date(timeIntervalSince1970: Double(millis) / 1000), seconds = offset(instant)
      return Moment(wall: instant.addingTimeInterval(Double(seconds)), offset: seconds)
    }
    if let taken = facts?.takenAt {
      return at(taken) { facts?.timeZone.flatMap(Self.zone)?.secondsFromGMT(for: $0) ?? 0 }
    }
    // Before the facts came: the clock the server read off the file.
    if let local = row.localDateTime {
      let seconds = Int((local - row.createdAt) / 1000)
      return Moment(wall: Date(timeIntervalSince1970: Double(local) / 1000), offset: abs(seconds) <= 18 * 3600 ? seconds : 0)
    }
    return at(row.createdAt) { here.secondsFromGMT(for: $0) }
  }

  /// `Asia/Hong_Kong`, `UTC+08:00`, `UTC-5`. Nil for what is neither.
  static func zone(_ name: String) -> TimeZone? {
    if let match = name.wholeMatch(of: /(?i)(?:utc|gmt)(?:([+-])(\d{1,2})(?::(\d{2}))?)?/) {
      let hours = match.2.flatMap { Int($0) } ?? 0, minutes = match.3.flatMap { Int($0) } ?? 0
      return TimeZone(secondsFromGMT: (match.1 == "-" ? -1 : 1) * (hours * 3600 + minutes * 60))
    }
    return TimeZone(identifier: name)
  }

  private func style(_ date: Date.FormatStyle.DateStyle, _ time: Date.FormatStyle.TimeStyle) -> Date.FormatStyle {
    var s = Date.FormatStyle(date: date, time: time, locale: locale, timeZone: .gmt)
    s.calendar.timeZone = .gmt
    return s
  }

  func time(_ m: Moment) -> String { m.wall.formatted(style(.omitted, .shortened)) }

  /// Wed, 1 Jan 2025, in the language's order: the viewer's title and the first part of the details' date, one style for both.
  func day(_ m: Moment) -> String {
    m.wall.formatted(style(.omitted, .omitted).weekday(.abbreviated).day().month(.abbreviated).year())
  }

  /// A wall-clock day (days since 1970), as `day(_:)` says it.
  func day(_ wallDay: Int) -> String { day(Moment(wall: Date(timeIntervalSince1970: Double(wallDay) * 86_400 + 43_200), offset: 0)) }

  /// Wed, 1 Jan 2025 · 12:34 GMT+01:00, in the language's order. The zone is said only where it is not the device's own at
  /// that moment: a photo taken here was taken at the time its clock showed.
  func date(_ m: Moment, here: TimeZone = .current) -> String {
    let day = day(m)
    let instant = m.wall.addingTimeInterval(-Double(m.offset))
    guard here.secondsFromGMT(for: instant) != m.offset else { return day + Self.separator + time(m) }
    let sign = m.offset < 0 ? "-" : "+", minutes = abs(m.offset) / 60
    func two(_ n: Int) -> String { n < 10 ? "0\(n)" : "\(n)" }
    return day + Self.separator + time(m) + " GMT\(sign)\(two(minutes / 60)):\(two(minutes % 60))"
  }

  // MARK: where

  func place(_ f: PhotoDetails) -> String? {
    let country = f.country.map { CountryNames.shown($0, in: strings.locale.locale) }
    let parts = [f.city, f.state, country].compactMap { $0?.isEmpty == false ? $0 : nil }
    return parts.isEmpty ? nil : parts.joined(separator: ", ")
  }

  func coordinates(_ f: PhotoDetails) -> String? {
    guard let a = f.latitude, let b = f.longitude else { return nil }
    let s = FloatingPointFormatStyle<Double>.number.precision(.fractionLength(4)).locale(Locale(identifier: "en_US_POSIX"))
    return a.formatted(s) + ", " + b.formatted(s)
  }

  // MARK: what it was taken with

  /// The make is put before the model unless the model says it already (`camera.utils.dart`).
  static func camera(_ make: String?, _ model: String?) -> String? {
    let make = make?.trimmingCharacters(in: .whitespaces) ?? "", model = model?.trimmingCharacters(in: .whitespaces) ?? ""
    if make.isEmpty { return model.isEmpty ? nil : model }
    if model.isEmpty { return make }
    let lower = model.lowercased()
    let says = make.lowercased().split(whereSeparator: \.isWhitespace).contains { word in
      guard lower.hasPrefix(word) else { return false }
      guard let next = lower.dropFirst(word.count).first else { return true }
      return !(next.isASCII && (next.isLetter || next.isNumber || next == "_"))
    }
    return says ? model : "\(make) \(model)"
  }

  private func number(_ v: Double, _ digits: Int) -> String {
    v.formatted(.number.precision(.fractionLength(0...digits)).grouping(.never).locale(locale))
  }

  func exposure(_ f: PhotoDetails) -> String {
    let time = f.exposureTime.flatMap { $0.isEmpty ? nil : "\($0) s" }
    return [time, f.iso.map { "ISO \($0)" }].compactMap(\.self).joined(separator: Self.separator)
  }

  func lens(_ f: PhotoDetails) -> String {
    [f.fNumber.map { "ƒ/" + number($0, 1) }, f.focalLength.map { number($0, 1) + " mm" }].compactMap(\.self)
      .joined(separator: Self.separator)
  }

  func file(_ row: ViewerRow, _ f: PhotoDetails?) -> String {
    let size = f?.fileSize.map { $0.formatted(.byteCount(style: .file).locale(locale)) }
    let pixels = row.width.flatMap { w in row.height.map { "\(w) × \($0)" } }
    return [pixels, size].compactMap(\.self).joined(separator: Self.separator)
  }

  /// Whether the server has the photo, and where it is beside that.
  static func whereabouts(onServer: Bool, onDevice: Bool, inCloud: Bool) -> (kept: StringKey, here: StringKey) {
    let here = inCloud ? S.viewer_in_icloud : !onDevice ? S.viewer_not_here : onServer ? S.viewer_also_here : S.viewer_only_here
    return (onServer ? S.viewer_backed_up : S.viewer_not_backed_up, here)
  }

  // MARK: for VoiceOver

  func label(_ row: ViewerRow?, video: Bool, motion: Bool, animated: Bool, day: String, place: String?) -> String {
    let kind = video ? strings(S.video) : motion ? "Live Photo" : animated ? "GIF" : strings(S.cleanup_photo)
    return [kind, day, place].compactMap { $0?.isEmpty == false ? $0 : nil }.joined(separator: ", ")
  }
}
