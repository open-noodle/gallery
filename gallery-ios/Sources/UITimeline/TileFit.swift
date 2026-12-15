import Foundation

// How a widget's items share its card (#1425), for the views that draw them (`WidgetTiles`, the memories shelf): moved here
// from the grid's model, which never draws an item.

/// How a widget's items fill its card when there are fewer than its grid holds (#1425): fewer, larger places rather than a
/// row of small ones over empty space.
public enum TileFit {
  /// How many items each row holds, for `count` items in at most `maxColumns` × `maxRows` places across `width` × `height`
  /// with `gap` between. `aspect` is the width over height the items look best at. Kept (`stretch` false), as faces are: the
  /// arrangement whose places hold the largest item of that shape. Stretched, as covers are: a short last row's items share
  /// its whole width, and the arrangement whose places are closest to that shape. A tie goes to fewer empty places, then to
  /// fewer columns.
  public static func rows(
    count: Int, maxColumns: Int, maxRows: Int, width: Double, height: Double, gap: Double, aspect: Double, stretch: Bool
  ) -> [Int] {
    let n = min(count, maxColumns * maxRows)
    guard n > 0, maxColumns > 0, maxRows > 0 else { return [] }
    var best: (rows: [Int], score: Double, empty: Int)?
    for columns in 1...maxColumns {
      let lines = (n + columns - 1) / columns
      guard lines <= maxRows else { continue }
      let rows = (0..<lines).map { min(columns, n - $0 * columns) }
      // As many columns as the widest row: a single row of two is two columns, whatever `columns` allowed.
      let across = rows.max() ?? 1
      let h = (height - Double(lines - 1) * gap) / Double(lines)
      func w(_ k: Int) -> Double { (width - Double(k - 1) * gap) / Double(k) }
      let score: Double
      if stretch {
        // How far each item's place is from the shape it looks best at, on average; lower is better.
        let off = rows.flatMap { k in Array(repeating: abs(log(w(k) / h / aspect)), count: k) }
        score = -off.reduce(0, +) / Double(n)
      } else {
        // The largest item of its shape a place holds.
        score = min(w(across), h * aspect)
      }
      let empty = stretch ? 0 : across * lines - n
      if let b = best, !(score > b.score + 1e-9 || (abs(score - b.score) <= 1e-9 && empty < b.empty)) { continue }
      best = (rows, score, empty)
    }
    return best?.rows ?? []
  }
}
