import Foundation

/// "a" or "az": the Hungarian article goes by the sound that follows, so a translation cannot know it before a number or a name. It says
/// `a(z) `, and this puts the right one once the text is filled in. `fixtures/hungarian_article` holds what both apps and the web agree on.
enum HungarianArticle {
  /// Stand for `a(z) ` and `A(z) ` in a pattern, so that the same words inside a name are left alone.
  private static let small: UInt32 = 0xE300
  static let large: UInt32 = 0xE301

  static func mark(_ pattern: String) -> String { pattern.replacing("a(z) ", with: "\u{E300}").replacing("A(z) ", with: "\u{E301}") }

  static func fill(_ text: String) -> String {
    let scalars = text.unicodeScalars
    guard scalars.contains(where: { $0.value == small || $0.value == large }) else { return text }
    var filled = String.UnicodeScalarView()
    for i in scalars.indices {
      let c = scalars[i]
      guard c.value == small || c.value == large else { filled.append(c); continue }
      let article = before(scalars[scalars.index(after: i)...]) ?? "a(z)"
      filled.append(contentsOf: ((c.value == large ? "A" + article.dropFirst() : article) + " ").unicodeScalars)
    }
    return String(filled)
  }

  /// The article of what `text` begins with, or nil when that cannot be told. Quotes, marks and pictures are passed over.
  static func before(_ text: Substring.UnicodeScalarView) -> String? {
    var last: Unicode.Scalar?
    for i in text.indices {
      let c = text[i]
      if digits.contains(c) { return last.map(signs.contains) == true || !takesAz(wholePart(text[i...])) ? "a" : "az" }
      if c.properties.isAlphabetic {
        guard c.value < 0x250 || (0x1E00...0x1EFF).contains(c.value) else { return nil }
        let base = String(c).decomposedStringWithCanonicalMapping.lowercased().unicodeScalars.first
        return base.map("aeiouæœø".unicodeScalars.contains) == true ? "az" : "a"
      }
      last = c
    }
    return nil
  }

  /// Whether a number is said with a vowel first: öt, ötven, ötszáz; egy, ezer, egymillió.
  private static func takesAz(_ digits: [Unicode.Scalar]) -> Bool { digits[0] == "5" || digits[0] == "1" && digits.count % 3 == 1 }

  /// The digits a number begins with up to its fraction, without the spaces between groups of three.
  private static func wholePart(_ text: Substring.UnicodeScalarView) -> [Unicode.Scalar] {
    var whole = Array(text.prefix(while: digits.contains)), rest = text.dropFirst(whole.count)
    while let space = rest.first, grouping.contains(space) {
      let group = rest.dropFirst().prefix(while: digits.contains)
      guard group.count == 3 else { break }
      whole += group
      rest = rest.dropFirst(4)
    }
    return whole
  }

  private static let digits: ClosedRange<Unicode.Scalar> = "0"..."9"
  private static let signs: Set<Unicode.Scalar> = ["-", "\u{2212}", "+"]
  private static let grouping: Set<Unicode.Scalar> = [" ", "\u{A0}", "\u{202F}"]
}
