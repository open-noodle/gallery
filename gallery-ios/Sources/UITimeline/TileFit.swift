import Foundation

// How a widget's items share its card (#1425), for the views that draw them (`WidgetTiles`, the memories shelf): moved here
// from the grid's model, which never draws an item.

/// How a widget's items fill its card when there are fewer than its grid holds (#1425): fewer, larger places rather than a
/// row of small ones over empty space.
public enum TileFit {
  /// How many items each row holds, for `count` items in at most `maxColumns` × `maxRows` places across `width` × `height`
  /// with `gap` between. `aspect` is the width over height the items look best at. Kept (`stretch` false), as faces are: the
  /// arrangement whose places hold the largest item of that shape, no larger than `largest` (nil: no cap), the largest an item is
  /// drawn, as a width at that shape; a tie goes to fewer empty places, then to fewer columns. So where several arrangements
  /// draw every item at its largest, the one with fewer columns and more rows fills the card, rather than one row over an empty
  /// band (more rows of items at their largest also leave the least height unused, so no further rule is needed).
  /// Stretched, as covers are: a short last row's items share its whole width, and the arrangement whose worst place is
  /// closest to that shape, so one cover stretched across a row is never averaged away by good ones (four on a wide card
  /// are two and two, not three and one); a tie goes to the closer places on average, then to fewer columns.
  public static func rows(
    count: Int, maxColumns: Int, maxRows: Int, width: Double, height: Double, gap: Double, aspect: Double, stretch: Bool,
    largest: Double? = nil
  ) -> [Int] {
    let n = min(count, maxColumns * maxRows)
    guard n > 0, maxColumns > 0, maxRows > 0 else { return [] }
    // Compared in order, lower is better: stretched, the worst place's distance from the shape, then the mean; kept,
    // the item a place holds (negated), then the empty places.
    var best: (rows: [Int], score: [Double])?
    for columns in 1...maxColumns {
      let lines = (n + columns - 1) / columns
      guard lines <= maxRows else { continue }
      let rows = (0..<lines).map { min(columns, n - $0 * columns) }
      // As many columns as the widest row: a single row of two is two columns, whatever `columns` allowed.
      let across = rows.max() ?? 1
      let h = (height - Double(lines - 1) * gap) / Double(lines)
      func w(_ k: Int) -> Double { (width - Double(k - 1) * gap) / Double(k) }
      let score: [Double]
      if stretch {
        // How far each item's place is from the shape it looks best at.
        let off = rows.flatMap { k in Array(repeating: abs(log(w(k) / h / aspect)), count: k) }
        score = [off.max() ?? 0, off.reduce(0, +) / Double(n)]
      } else {
        // The largest item of its shape a place holds, never more than an item is drawn at, and how many places are left empty.
        score = [-min(w(across), h * aspect, largest ?? .infinity), Double(across * lines - n)]
      }
      // Columns rise through the loop, so only a strictly better arrangement replaces one with fewer.
      if let b = best, !better(score, b.score) { continue }
      best = (rows, score)
    }
    return best?.rows ?? []
  }

  /// Whether `a` is lower than `b` in the first place they differ by more than rounding.
  private static func better(_ a: [Double], _ b: [Double]) -> Bool {
    for (x, y) in zip(a, b) where abs(x - y) > 1e-9 { return x < y }
    return false
  }
}
