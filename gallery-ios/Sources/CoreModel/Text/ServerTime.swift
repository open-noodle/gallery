// Server times for the REST answers of 26 to 28. CoreSync reads its own with the same rules (Payload.swift); this copy is for
// the modules that do not see CoreSync. By hand, because Foundation's calendar is Julian before 1582.

/// Epoch milliseconds, or nil for what is no date. A date alone is its midnight in UTC, as is a date without a zone.
public func serverMillis(_ text: String) -> Int64? {
  var text = text
  return text.withUTF8 { bytes in
    var reader = ServerTimeReader(bytes: bytes)
    return reader.read()
  }
}

/// `2031-02-03T04:05:06Z`, with milliseconds only where there are some, for years 0 to 9999 (as Android sends it).
public func serverText(millis: Int64) -> String {
  let day = millis >= 0 ? millis / 86_400_000 : (millis - 86_399_999) / 86_400_000
  let inDay = millis - day * 86_400_000
  let (y, m, d) = civilDay(day)
  func two(_ n: Int64) -> String { n < 10 ? "0\(n)" : "\(n)" }
  let ms = inDay % 1000
  let year = String(repeating: "0", count: max(0, 4 - "\(y)".count)) + "\(y)"
  let fraction = ms == 0 ? "" : ms < 10 ? ".00\(ms)" : ms < 100 ? ".0\(ms)" : ".\(ms)"
  return "\(year)-\(two(m))-\(two(d))T\(two(inDay / 3_600_000)):\(two(inDay / 60_000 % 60)):\(two(inDay / 1000 % 60))\(fraction)Z"
}

private struct ServerTimeReader {
  let bytes: UnsafeBufferPointer<UInt8>
  var at = 0

  init(bytes: UnsafeBufferPointer<UInt8>) { self.bytes = bytes }

  private var isAtEnd: Bool { at == bytes.count }

  private mutating func take(_ character: Character) -> Bool {
    guard at < bytes.count, bytes[at] == character.asciiValue else { return false }
    at += 1
    return true
  }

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
    guard let digits = number(sign == nil ? 4...4 : 4...6), take("-"), let month = number(2...2), take("-"),
          let day = number(2...2) else { return nil }
    let year = digits * (sign ?? 1)
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    let days: Int64 = month == 2 ? (leap ? 29 : 28) : [4, 6, 9, 11].contains(month) ? 30 : 31
    guard (1...12).contains(month), day >= 1, day <= days else { return nil }
    return epochDay(year, month, day)
  }

  private mutating func clock() -> Int64? {
    guard let hour = number(2...2), hour < 24, take(":"), let minute = number(2...2), minute < 60 else { return nil }
    var millis: Int64 = 0
    if take(":") {
      guard let second = number(2...2), second < 60 else { return nil }
      millis = second * 1000
      if take(".") {
        let start = at
        var fraction: Int64 = 0
        while at < bytes.count, (0x30...0x39).contains(bytes[at]) {
          if at - start < 3 { fraction = fraction * 10 + Int64(bytes[at] - 0x30) }
          at += 1
        }
        switch at - start {
        case 0: return nil
        case 1: millis += fraction * 100
        case 2: millis += fraction * 10
        default: millis += fraction
        }
      }
    }
    return (hour * 60 + minute) * 60_000 + millis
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

/// Howard Hinnant's days_from_civil and civil_from_days: the Gregorian calendar of all years.
private func epochDay(_ year: Int64, _ month: Int64, _ day: Int64) -> Int64 {
  let y = month <= 2 ? year - 1 : year
  let era = (y >= 0 ? y : y - 399) / 400
  let yoe = y - era * 400
  let doy = (153 * (month > 2 ? month - 3 : month + 9) + 2) / 5 + day - 1
  let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
  return era * 146_097 + doe - 719_468
}

private func civilDay(_ days: Int64) -> (Int64, Int64, Int64) {
  let z = days + 719_468
  let era = (z >= 0 ? z : z - 146_096) / 146_097
  let doe = z - era * 146_097
  let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365
  let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
  let mp = (5 * doy + 2) / 153
  let d = doy - (153 * mp + 2) / 5 + 1
  let m = mp < 10 ? mp + 3 : mp - 9
  return (yoe + era * 400 + (m <= 2 ? 1 : 0), m, d)
}
