// Fuzzy matching: the pickers' search fields and typing use it alike. The text is split into words;
// each typed word must match some word of the name, in any order, in one of three ways: by its start, as the end of a number
// ("24" matches 2024), or with one typo (a letter missing, extra, wrong or swapped) in a typed word of three letters or more,
// never in a number.
// Case and diacritics are ignored. Letters are compared by code point, as on Android: in Hindi or Thai a vowel sign joins the letter
// before it into one character, which a name typed halfway does not have yet.

/// How well a name matches. Higher is better: more typed words matched by the start of a word, then more matched whole.
public struct FuzzyScore: Comparable, Hashable, Sendable {
  public let prefixes: Int
  public let exact: Int

  public static func < (a: FuzzyScore, b: FuzzyScore) -> Bool { (a.prefixes, a.exact) < (b.prefixes, b.exact) }
}

public enum Fuzzy {
  /// Folded words: lower case without diacritics, split at anything that is not a letter or a digit.
  public static func words(_ text: String) -> [String] {
    let folded = String(decoding: foldedUnits(text), as: UTF16.self)
    return folded.unicodeScalars.split { !($0.properties.isAlphabetic || $0.properties.numericType != nil) }
      .map { String(String.UnicodeScalarView($0)) }
  }

  /// Nil when some typed word matches no word of the name. Nothing typed matches everything, with the lowest score.
  public static func score(_ name: String, _ typed: String) -> FuzzyScore? {
    let wanted = words(typed)
    guard !wanted.isEmpty else { return FuzzyScore(prefixes: 0, exact: 0) }
    let have = words(name).map { Array($0.unicodeScalars) }
    var prefixes = 0, exact = 0
    for typedWord in wanted {
      let q = Array(typedWord.unicodeScalars)
      var best = Hit.none
      for w in have {
        best = max(best, hit(q, w))
        if best == .whole { break }
      }
      switch best {
      case .none: return nil
      case .typo, .ending: break
      case .prefix: prefixes += 1
      case .whole:
        prefixes += 1
        exact += 1
      }
    }
    // The whole name typed is the most exact of all.
    if wanted == words(name) { exact += 1 }
    return FuzzyScore(prefixes: prefixes, exact: exact)
  }

  /// The name itself, case and diacritics ignored, and anything that is not a letter or a digit (a tag's #): Return applies
  /// a suggestion only on this.
  public static func isSame(_ name: String, _ typed: String) -> Bool {
    let wanted = words(typed)
    return !wanted.isEmpty && wanted == words(name)
  }

  /// Those that match, best first, then those with more photos, then in their own order. With nothing typed, all of them in
  /// their own order: a list keeps its order (by count) while its field is empty.
  public static func ranked<T>(_ items: [T], _ typed: String, name: (T) -> String, count: (T) -> Int? = { _ in nil }) -> [T] {
    guard !words(typed).isEmpty else { return items }
    return items.enumerated().compactMap { at, item in score(name(item), typed).map { (score: $0, count: count(item) ?? 0, at: at, item: item) } }
      .sorted { a, b in
        if a.score != b.score { return a.score > b.score }
        if a.count != b.count { return a.count > b.count }
        return a.at < b.at
      }
      .map(\.item)
  }

  private enum Hit: Int, Comparable {
    case none, typo, ending, prefix, whole
    static func < (a: Hit, b: Hit) -> Bool { a.rawValue < b.rawValue }
  }

  private static func hit(_ q: [Unicode.Scalar], _ w: [Unicode.Scalar]) -> Hit {
    if q == w { return .whole }
    if w.starts(with: q) { return .prefix }
    if q.count >= 2, q.allSatisfy(\.isASCIIDigit), w.count > q.count, w.suffix(q.count).elementsEqual(q) { return .ending }
    // A typo is forgiven in words, never in numbers: 2022 is not 2023.
    guard q.count >= 3, !q.allSatisfy(\.isASCIIDigit) else { return .none }
    // A typo in the first letter, other than its swap with the second, needs four letters typed: three would find "Untagged"
    // for "jun".
    let swapped = q.count > 1 && w.count > 1 && q[0] == w[1] && q[1] == w[0]
    if q.count < 4, q.first != w.first, !swapped { return .none }
    // The start of the word as long as what was typed, or a letter longer or shorter: one edit apart.
    for d in [0, 1, -1] {
      let start = Array(w.prefix(max(0, q.count + d)))
      if start.count >= q.count - 1, oneEdit(q, start) { return .typo }
    }
    return .none
  }

  /// Equal, or one letter missing, extra, wrong, or two neighbours swapped.
  static func oneEdit(_ a: [Unicode.Scalar], _ b: [Unicode.Scalar]) -> Bool {
    if a == b { return true }
    guard abs(a.count - b.count) <= 1 else { return false }
    var i = 0
    while i < a.count, i < b.count, a[i] == b[i] { i += 1 }
    if a.count == b.count {
      if a[(i + 1)...] == b[(i + 1)...] { return true }
      return i + 1 < a.count && a[i] == b[i + 1] && a[i + 1] == b[i] && a[(i + 2)...] == b[(i + 2)...]
    }
    return a.count > b.count ? a[(i + 1)...] == b[i...] : a[i...] == b[(i + 1)...]
  }
}

extension Unicode.Scalar {
  fileprivate var isASCIIDigit: Bool { ("0"..."9").contains(self) }
}
