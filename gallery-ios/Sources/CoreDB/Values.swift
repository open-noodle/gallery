import Foundation

/// 0001-01-01 to 9999-12-31, both at midnight UTC: what `clampedDateTime` allows in the Flutter app.
private let firstTime: Int64 = -62_135_596_800_000
private let lastTime: Int64 = 253_402_214_400_000
private let day: Int64 = 86_400_000

public func clampTime(_ epochMillis: Int64) -> Int64 { min(max(epochMillis, firstTime), lastTime) }

/// The day of a wall clock stored as if it were UTC, since 1970.
public func wallDay(_ localDateTime: Int64) -> Int64 { floorDiv(clampTime(localDateTime), day) }

/// The day of an instant, for a person in `zone`.
public func localDay(_ instant: Int64, _ zone: TimeZone) -> Int64 {
  let instant = clampTime(instant)
  let offset = zone.secondsFromGMT(for: Date(timeIntervalSince1970: Double(floorDiv(instant, 1000))))
  return floorDiv(instant + Int64(offset) * 1000, day)
}

private func floorDiv(_ a: Int64, _ b: Int64) -> Int64 {
  let quotient = a / b
  return a % b < 0 ? quotient - 1 : quotient
}

/// The average color of a thumbhash as opaque ARGB, or 0 (which is never a color here) when there is none to be had.
public func thumbhashColor(_ hash: Data?) -> UInt32 {
  guard let hash, hash.count >= 5 else { return 0 }
  func at(_ i: Int) -> Int { Int(hash[hash.startIndex + i]) }
  let header = at(0) | at(1) << 8 | at(2) << 16
  let l = Float(header & 63) / 63
  let p = Float(header >> 6 & 63) / 31.5 - 1
  let q = Float(header >> 12 & 63) / 31.5 - 1
  let b = l - 2 / 3 * p
  let r = (3 * l - b + q) / 2
  let g = r - q
  func channel(_ value: Float) -> UInt32 { UInt32((max(0, min(1, value)) * 255).rounded()) }
  return 0xFF << 24 | channel(r) << 16 | channel(g) << 8 | channel(b)
}
