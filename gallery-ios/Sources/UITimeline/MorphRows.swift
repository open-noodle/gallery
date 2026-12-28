/// The rows on screen between three photos a row and one a row at its own shape (Android `MorphRows`). Each row is one
/// frame. While they stretch, every row is as tall as the pinched photo's; then the photo in the pinched photo's column
/// gives way to the one the nearest level has there, inside that frame, which does not change; and only after that does the
/// frame go to where the nearest level has that photo, at its shape. So no photo is ever seen behind another one's edges.
struct MorphRows {
  struct Row: Equatable {
    /// The three-a-row grid's photos in this row, by the column they stand in on screen; nil for an empty cell.
    var photos: [Int?]
    /// The photo the nearest level has here, if any.
    var comes: Int?
    var top: Double, tall: Double
  }

  /// The share of the way, at the nearest end, in which the photos around the pinched one give way to the nearest level's.
  static let handOver = 0.3
  /// Where they have: from here on the frames go to the shapes of the photos now in them.
  static let faded = 0.12

  private(set) var rows: [Row] = []
  /// How far the photos that come have faded in, 0 to 1.
  let fade: Double
  /// The pinched photo's column on screen, its left edge, how wide a photo is and how far apart two are.
  let middle: Int
  let left: Double, width: Double, step: Double

  /// `f`: 0 at the nearest level, 1 at three a row; `pn` and `pf` are where those two levels stand now.
  init(near: GridLayout, _ pn: Pinch.Placed, far: GridLayout, _ pf: Pinch.Placed, anchor: Int, f: Double, height: Double) {
    let smooth = { (t: Double) in t * t * (3 - 2 * t) }
    let land = smooth((1 - f / MorphRows.faded).clamped(0, 1))
    let mix = { (a: Double, b: Double) in a + (b - a) * land }
    fade = ((MorphRows.handOver - f) / (MorphRows.handOver - MorphRows.faded)).clamped(0, 1)
    middle = far.visual(far.column(anchor))
    left = mix(pf.x + far.left(anchor) * pf.scale, pn.x + near.left(anchor) * pn.scale)
    width = mix(far.cell * pf.scale, near.cell * pn.scale)
    step = mix(far.pitch * pf.scale, near.pitch * pn.scale)

    // One stretch for every row: the pinched photo's, from a square to its shape. Its center stays where the pinch keeps it.
    let stretch = 1 + (near.cellHeight(anchor) / near.cell - 1) * smooth(1 - f), s = pf.scale * stretch
    let farTall = far.cell * s, center = pf.y + (far.top(anchor) + far.cell / 2) * pf.scale
    let farY = { (section: Int, row: Int) in center - farTall / 2 + (far.top(section: section, row: row) - far.top(anchor)) * s }
    let size = near.index.size, at = (section: far.sectionOf(anchor), row: far.slot(anchor) / far.cols)
    for way in [1, -1] {
      var row: (section: Int, row: Int)? = at, p = anchor
      var farTop = farY(at.section, at.row), nearTop = pn.y + near.top(p) * pn.scale, nearTall = near.cellHeight(p) * pn.scale
      while true {
        let y = mix(farTop, nearTop), tall = mix(farTall, nearTall)
        if way > 0 ? y > height : y + tall < 0 { break }
        // The pinched photo's row is met going down.
        if way > 0 || p != anchor {
          let photos = (0..<far.cols).map { c in row.flatMap { MorphRows.photo(far, $0.section, $0.row, c) } }
          rows.append(Row(photos: photos, comes: (0..<size).contains(p) ? p : nil, top: y, tall: tall))
        }
        row = row.flatMap { MorphRows.beside(far, $0.section, $0.row, way) }
        p += way
        let isPhoto = (0..<size).contains(p)
        if row == nil && !isPhoto { break }
        // Past an end of either grid its rows go on as they were.
        farTop = row.map { farY($0.section, $0.row) } ?? farTop + Double(way) * far.pitch * s
        let before = (top: nearTop, tall: nearTall)
        nearTall = (isPhoto ? near.cellHeight(p) : near.cell) * pn.scale
        nearTop =
          isPhoto
          ? pn.y + near.top(p) * pn.scale
          : way > 0 ? before.top + before.tall + near.gap * pn.scale : before.top - near.gap * pn.scale - nearTall
      }
    }
  }

  private static func photo(_ g: GridLayout, _ section: Int, _ row: Int, _ column: Int) -> Int? {
    let i = g.starts[section] + row * g.cols + g.visual(column) - g.lead
    return (g.starts[section]..<g.end(section)).contains(i) ? i : nil
  }

  private static func beside(_ g: GridLayout, _ section: Int, _ row: Int, _ way: Int) -> (section: Int, row: Int)? {
    let r = row + way
    if r >= g.hidden && r < g.rows(section) { return (section, r) }
    let s = section + way
    guard s >= 0, s < g.sections else { return nil }
    return (s, way > 0 ? g.hidden : g.rows(s) - 1)
  }
}
