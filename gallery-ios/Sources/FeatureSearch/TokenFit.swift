import Foundation

/// The search field's tokens on one line, at any width (issue 1420). The system's field does not shorten its tokens: where they
/// were wider than the field, as a filter and "Similar to this photo" on an iPhone SE, the last one wrapped below the capsule.
/// The longest token gives way first, letter by letter with "…", down to its symbol alone; the others keep their words as long
/// as they can.
enum TokenFit {
  static let ellipsis = "…"

  /// What each token says so that all of them, as `width` measures them together, fit in `room`. Unchanged when they fit;
  /// as short as they go (symbols only) when even that does not. `width` is given tokens by their place, with their words.
  static func fit(_ texts: [String], room: CGFloat, width measure: ([(Int, String)]) -> CGFloat) -> [String] {
    func width(_ texts: [String]) -> CGFloat { measure(Array(texts.enumerated())) }
    func width(_ i: Int, _ text: String) -> CGFloat { measure([(i, text)]) }
    var shown = texts
    guard !texts.isEmpty, width(shown) > room else { return shown }
    // Characters, not UTF-16 units: a cut never splits a letter or an emoji.
    var kept = texts.map(\.count)
    while width(shown) > room {
      // The widest that still has words to give.
      let candidates = shown.indices.filter { kept[$0] > 0 }
      guard let i = candidates.max(by: { width($0, shown[$0]) < width($1, shown[$1]) }) else { break }
      let excess = width(shown) - room
      let target = width(i, shown[i]) - excess
      // The most letters of this token that bring the row within its room; none: its symbol alone, and the next one gives.
      var low = 0, high = kept[i] - 1, best = 0
      while low <= high {
        let mid = (low + high) / 2
        if width(i, cut(texts[i], mid)) <= target {
          best = mid
          low = mid + 1
        } else {
          high = mid - 1
        }
      }
      // A word cut short reads worse than one left out: back to the end of the last whole word, when that costs a few letters.
      let words = texts[i].prefix(best)
      if best < kept[i], let space = words.lastIndex(of: " "), words.distance(from: space, to: words.endIndex) <= 4,
        words.distance(from: words.startIndex, to: space) > 0
      {
        best = words.distance(from: words.startIndex, to: space)
      }
      kept[i] = best
      shown[i] = cut(texts[i], best)
    }
    return shown
  }

  /// The first `count` letters and "…"; nothing at all for none.
  static func cut(_ text: String, _ count: Int) -> String {
    guard count > 0 else { return "" }
    guard count < text.count else { return text }
    let words = String(text.prefix(count)).trimmingCharacters(in: .whitespaces)
    return words + ellipsis
  }
}
