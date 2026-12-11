import Foundation

// Text as Dart and Kotlin see it: arrays of UTF-16 units. Swift's own comparison goes by meaning, and the three apps must
// sort and find the same things.

/// Swift compares strings by canonical equivalence, where "é" written in two ways is equal. Dart compares UTF-16 units,
/// and the order must be the same in every app.
package func utf16Order(_ a: String, _ b: String) -> Int {
  for (x, y) in zip(a.utf16, b.utf16) where x != y { return x < y ? -1 : 1 }
  return a.utf16.count - b.utf16.count
}

/// Dart's `String.trim`: Unicode White_Space plus the byte order mark.
func dartTrim(_ text: String) -> String {
  func isSpace(_ c: Unicode.Scalar) -> Bool { c.properties.isWhitespace || c.value == 0xFEFF }
  var s = text.unicodeScalars[...]
  while let c = s.first, isSpace(c) { s.removeFirst() }
  while let c = s.last, isSpace(c) { s.removeLast() }
  return String(s)
}

extension Array<UInt16> {
  func startsWith(_ run: [UInt16]) -> Bool { count >= run.count && self[..<run.count].elementsEqual(run) }

  func containsRun(_ run: [UInt16]) -> Bool {
    run.isEmpty || (count >= run.count && (0...(count - run.count)).contains { self[$0..<($0 + run.count)].elementsEqual(run) })
  }
}

private let plainByLetter: [UInt16: [UInt16]] = {
  var out: [UInt16: [UInt16]] = [:]
  for line in plainLetters.utf16.split(separator: 0x0A) {
    guard let at = line.firstIndex(of: 0x3D) else { continue }
    for unit in line[line.index(after: at)...] { out[unit] = Array(line[..<at]) }
  }
  return out
}()

/// Without marks and case: what typing is matched by. `removeDiacritics(text).toLowerCase()` in Dart.
func foldedUnits(_ text: String) -> [UInt16] {
  var plain: [UInt16] = []
  for unit in text.utf16 where !(0x300...0x36F).contains(unit) {
    if let letters = plainByLetter[unit] { plain += letters } else { plain.append(unit) }
  }
  return Array(String(decoding: plain, as: UTF16.self).lowercased().utf16)
}

/// Orders by what `foldedUnits` makes of the names, then by where they were: the order of equals never changes.
func sortedByFoldedName<T>(_ items: [T], _ name: (T) -> String) -> [T] {
  items.enumerated().map { (at: $0.offset, item: $0.element, key: foldedUnits(dartTrim(name($0.element)))) }
    .sorted { $0.key == $1.key ? $0.at < $1.at : $0.key.lexicographicallyPrecedes($1.key) }.map(\.item)
}
