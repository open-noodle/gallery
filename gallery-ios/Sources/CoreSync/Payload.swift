import CoreModel
import Foundation

/// A line that names nothing: without its id there is no row to write.
struct Undecodable: Error {
  let why: String
}

/// A JSON object as it was parsed, never changed.
struct JSONObject: @unchecked Sendable {
  private let values: NSDictionary

  private init(values: NSDictionary) { self.values = values }

  static let empty = JSONObject(values: NSDictionary())

  /// Nil for anything but an object.
  init?(parsing data: Data) {
    guard let values = parsedJSON(data) as? NSDictionary else { return nil }
    self.values = values
  }

  init?(parsing text: String) { self.init(parsing: Data(text.utf8)) }

  init?(_ value: Any?) {
    guard let values = value as? NSDictionary else { return nil }
    self.values = values
  }

  subscript(name: String) -> Any? { values[name] }
  func object(_ name: String) -> JSONObject? { JSONObject(values[name]) }
  func text(_ name: String) -> String? { values[name] as? String }
  func list(_ name: String) -> [Any]? { values[name] as? [Any] }

  func int(_ name: String) -> Int? { (values[name] as? NSNumber).flatMap { $0.isBool ? nil : Int(exactly: $0) } }

  var json: String {
    let options: JSONSerialization.WritingOptions = [.sortedKeys, .withoutEscapingSlashes]
    let data = (try? JSONSerialization.data(withJSONObject: values, options: options)) ?? Data("{}".utf8)
    return String(decoding: data, as: UTF8.self)
  }
}

extension NSNumber {
  fileprivate var isBool: Bool { CFGetTypeID(self) == CFBooleanGetTypeID() }
}

/// The `data` of one line, read field by field. A field that an older server lacks, or that has another form, is nil or its
/// default: only a missing id makes a line `Undecodable`.
///
/// Read by hand and not with the models of CoreREST, because those fail on what the schema says is required, sync runs on
/// servers older than the schema, and a failure here stops everything behind it. `SyncEntityTests` holds the fields read here
/// against the schema.
struct Payload {
  private let json: JSONObject
  /// For a test: what was asked for.
  private let asked: ((String) -> Void)?

  init(_ json: JSONObject, asked: ((String) -> Void)? = nil) {
    self.json = json
    self.asked = asked
  }

  private func value(_ name: String) -> Any? {
    asked?(name)
    return json[name]
  }

  private enum Primitive {
    case text(String)
    case bool(Bool)
    case number(NSNumber)
  }

  private func primitive(_ name: String) -> Primitive? {
    switch value(name) {
    case let text as String: .text(text)
    case let number as NSNumber: number.isBool ? .bool(number.boolValue) : .number(number)
    default: nil
    }
  }

  func id(_ name: String) throws -> RemoteId {
    guard let id = idOrNil(name) else { throw Undecodable(why: "no \(name)") }
    return id
  }

  func idOrNil(_ name: String) -> RemoteId? { if case let .text(text) = primitive(name) { RemoteId(text) } else { nil } }

  func text(_ name: String, _ fallback: String = "") -> String { textOrNil(name) ?? fallback }

  func textOrNil(_ name: String) -> String? {
    switch primitive(name) {
    case let .text(text): text
    case let .bool(bool): bool ? "true" : "false"
    case let .number(number): number.stringValue
    case nil: nil
    }
  }

  func bool(_ name: String, _ fallback: Bool = false) -> Bool {
    switch primitive(name) {
    case let .bool(bool): bool
    case .text("true"): true
    case .text("false"): false
    default: fallback
    }
  }

  /// Nil where it is absent, null or not a truth value: a space's settings tell null (the server's default) from false.
  func boolOrNil(_ name: String) -> Bool? {
    let yes = bool(name, true), no = bool(name, false)
    return yes == no ? yes : nil
  }

  func int(_ name: String) -> Int64 { intOrNil(name) ?? 0 }

  func intOrNil(_ name: String) -> Int64? {
    switch primitive(name) {
    case let .text(text): Int64(text) ?? Double(text).flatMap(Self.whole)
    case let .number(number): Int64(exactly: number) ?? Self.whole(number.doubleValue)
    default: nil
    }
  }

  func real(_ name: String) -> Double { realOrNil(name) ?? 0 }

  func realOrNil(_ name: String) -> Double? {
    let real: Double? = switch primitive(name) {
    case let .text(text): Double(text)
    case let .number(number): number.doubleValue
    default: nil
    }
    return real.flatMap { $0.isFinite ? $0 : nil }
  }

  /// Towards zero, and the largest there is for what is larger.
  private static func whole(_ real: Double) -> Int64? {
    guard real.isFinite else { return nil }
    return Int64(exactly: real.rounded(.towardZero)) ?? (real < 0 ? .min : .max)
  }

  func time(_ name: String) -> Int64 { timeOrNil(name) ?? 0 }

  func timeOrNil(_ name: String) -> Int64? { if case let .text(text) = primitive(name) { parseTime(text) } else { nil } }

  func bytesOrNil(_ name: String) -> Data? {
    guard case let .text(text) = primitive(name) else { return nil }
    return Data(base64Encoded: text)
  }

  /// A JSON object, with its keys in order.
  func jsonText(_ name: String) -> String { objectOrNil(name)?.json ?? "{}" }

  func objectOrNil(_ name: String) -> JSONObject? { JSONObject(value(name)) }

  /// The objects of a list.
  func objects(_ name: String) -> [Payload] { ((value(name) as? [Any]) ?? []).compactMap { JSONObject($0).map { Payload($0) } } }
}

// MARK: Times

/// Epoch milliseconds, or nil for what is no date. A date alone is its midnight in UTC, as is a date without a zone.
///
/// By hand, because Foundation's calendar is Julian before 1582 and servers count in the Gregorian one of all years.
func parseTime(_ text: String) -> Int64? {
  var text = text
  return text.withUTF8 { bytes in
    var reader = TimeReader(bytes: bytes)
    return reader.read()
  }
}

private struct TimeReader {
  let bytes: UnsafeBufferPointer<UInt8>
  var at = 0

  init(bytes: UnsafeBufferPointer<UInt8>) { self.bytes = bytes }

  private var isAtEnd: Bool { at == bytes.count }

  private mutating func take(_ character: Character) -> Bool {
    guard at < bytes.count, bytes[at] == character.asciiValue else { return false }
    at += 1
    return true
  }

  /// As many digits as there are, if that many are allowed.
  private mutating func number(_ digits: ClosedRange<Int>) -> Int64? {
    let start = at
    var value: Int64 = 0
    while at < bytes.count, at - start < digits.upperBound, (0x30...0x39).contains(bytes[at]) {
      value = value * 10 + Int64(bytes[at] - 0x30)
      at += 1
    }
    return digits.contains(at - start) ? value : nil
  }

  mutating func read() -> Int64? {
    guard let day = day() else { return nil }
    if isAtEnd { return day * 86_400_000 }
    guard take("T") || take("t"), let millis = clock(), let offset = offset(), isAtEnd else { return nil }
    return day * 86_400_000 + millis - offset * 60_000
  }

  private mutating func day() -> Int64? {
    let sign: Int64? = take("-") ? -1 : take("+") ? 1 : nil
    // JavaScript writes years beyond four digits with a sign and six.
    guard let digits = number(sign == nil ? 4...4 : 4...6), take("-"), let month = number(2...2), take("-"),
          let day = number(2...2) else { return nil }
    let year = digits * (sign ?? 1)
    guard (1...12).contains(month), day >= 1, day <= Self.days(in: month, of: year) else { return nil }
    return epochDay(year, month, day)
  }

  private static func days(in month: Int64, of year: Int64) -> Int64 {
    switch month {
    case 2: year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) ? 29 : 28
    case 4, 6, 9, 11: 30
    default: 31
    }
  }

  private mutating func clock() -> Int64? {
    guard let hour = number(2...2), hour < 24, take(":"), let minute = number(2...2), minute < 60 else { return nil }
    var millis: Int64 = 0
    if take(":") {
      guard let second = number(2...2), second < 60 else { return nil }
      millis = second * 1000
      if take(".") {
        guard let fraction = fraction() else { return nil }
        millis += fraction
      }
    }
    return (hour * 60 + minute) * 60_000 + millis
  }

  private mutating func fraction() -> Int64? {
    let start = at
    var millis: Int64 = 0
    while at < bytes.count, (0x30...0x39).contains(bytes[at]) {
      if at - start < 3 { millis = millis * 10 + Int64(bytes[at] - 0x30) }
      at += 1
    }
    switch at - start {
    case 0: return nil
    case 1: return millis * 100
    case 2: return millis * 10
    default: return millis
    }
  }

  /// In minutes.
  private mutating func offset() -> Int64? {
    if isAtEnd || take("Z") || take("z") { return 0 }
    let sign: Int64
    if take("+") { sign = 1 } else if take("-") { sign = -1 } else { return nil }
    guard let hour = number(2...2), hour <= 18 else { return nil }
    if isAtEnd { return sign * hour * 60 }
    _ = take(":")
    guard let minute = number(2...2), minute < 60 else { return nil }
    return sign * (hour * 60 + minute)
  }
}

/// Days since 1970 in the Gregorian calendar of all years, counted from 1 March (Howard Hinnant's days_from_civil).
func epochDay(_ year: Int64, _ month: Int64, _ day: Int64) -> Int64 {
  let y = month <= 2 ? year - 1 : year
  let era = (y >= 0 ? y : y - 399) / 400
  let ofEra = y - era * 400
  let ofYear = (153 * (month > 2 ? month - 3 : month + 9) + 2) / 5 + day - 1
  return era * 146_097 + ofEra * 365 + ofEra / 4 - ofEra / 100 + ofYear - 719_468
}

/// `H:MM:SS.ffffff`, the duration of the first asset payload, in milliseconds.
func parseDuration(_ text: String) -> Int64? {
  let parts = text.split(separator: ":", omittingEmptySubsequences: false)
  guard parts.count == 3, let hours = Int64(parts[0]), let minutes = Int64(parts[1]), let seconds = Double(parts[2]),
        [hours, minutes].allSatisfy({ (-(1 << 32)...1 << 32).contains($0) }), abs(seconds) < 1e12 else { return nil }
  return (hours * 60 + minutes) * 60_000 + Int64((seconds * 1000).rounded())
}
