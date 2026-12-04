/// Fixed-cell layout of one density. Everything is arithmetic plus a binary search, so any photo is O(log sections), and a
/// whole layout is made from the days, not from the photos.
public final class GridLayout {
  let index: TimelineIndex, width: Double, cols: Int, gap: Double, group: Grouping, header: Double, rtl: Bool, flow: Bool
  let cell: Double, pitch: Double, bottom: Double
  /// Rows drawn into one page at the dense levels.
  let rowsPerPage: Int
  /// Empty cells before the first photo of a flow, so that a photo keeps its cell at another density or in another
  /// snapshot. The whole rows among them take no room: they only keep the pages cut where they were.
  let lead: Int
  var hidden: Int { lead / cols }
  let starts: [Int], tops: [Double], height: Double
  /// Where each day, month or year starts, when they are labels and not sections.
  let marks: [Int]
  /// Headings only between sections: the first one starts straight at the top.
  let gaps: Bool
  /// Where the first photo row begins, or its heading when it has one.
  var first: Double { (tops.first ?? 0) + (gaps ? header : 0) }

  init(
    _ index: TimelineIndex, width: Double, cols: Int, gap: Double, group: Grouping, header: Double, top: Double, bottom: Double,
    rtl: Bool, flow: Bool = false, gaps: Bool = false, lead: Int = 0
  ) {
    self.index = index
    self.width = width
    self.cols = cols
    self.gap = gap
    self.group = group
    self.header = header
    self.rtl = rtl
    self.flow = flow
    self.gaps = gaps
    self.bottom = bottom
    cell = (width - gap * Double(cols - 1)) / Double(cols)
    pitch = cell + gap
    rowsPerPage = GridLayout.rowsPerPage(pitch)
    let s = index.starts(group)
    marks = flow ? s : []
    starts = flow ? (index.size > 0 ? [0] : []) : s
    let n = flow ? GridLayout.wrap(lead, cols * rowsPerPage) : 0
    self.lead = n
    var t: [Double] = []
    t.reserveCapacity(starts.count)
    var y = gaps ? top - header : top
    for k in starts.indices {
      t.append(y)
      let count = (k + 1 < starts.count ? starts[k + 1] : index.size) - starts[k]
      y += header + Double((count + n % cols + cols - 1) / cols) * pitch
    }
    tops = t
    height = y + bottom
  }

  /// The same grid starting in another cell. Cheap: the lists are shared.
  private init(_ o: GridLayout, lead n: Int) {
    index = o.index
    width = o.width
    cols = o.cols
    gap = o.gap
    group = o.group
    header = o.header
    rtl = o.rtl
    flow = o.flow
    gaps = o.gaps
    cell = o.cell
    pitch = o.pitch
    bottom = o.bottom
    rowsPerPage = o.rowsPerPage
    starts = o.starts
    tops = o.tops
    marks = o.marks
    lead = n
    height = (o.tops.first ?? 0) + Double((o.index.size + n % o.cols + o.cols - 1) / o.cols) * o.pitch + o.bottom
  }

  static func rowsPerPage(_ pitch: Double) -> Int { max(2, Int(170 / pitch)) }
  private static func wrap(_ n: Int, _ m: Int) -> Int { (n % m + m) % m }

  func starting(at n: Int) -> GridLayout {
    let to = flow ? GridLayout.wrap(n, cols * rowsPerPage) : 0
    return to == lead ? self : GridLayout(self, lead: to)
  }

  var sections: Int { starts.count }
  /// The mark an item belongs to, as a range of items.
  func span(_ k: Int) -> Range<Int> { marks[k]..<(k + 1 < marks.count ? marks[k + 1] : index.size) }
  func markOf(_ i: Int) -> Int { floorIndex(marks, i) }
  func end(_ s: Int) -> Int { s + 1 < starts.count ? starts[s + 1] : index.size }
  /// One past the last row. Rows are counted with the hidden ones, so the first is `hidden`.
  func rows(_ s: Int) -> Int { (end(s) - starts[s] + lead + cols - 1) / cols }
  /// The cell of an item, counted from the start of its section.
  func slot(_ i: Int) -> Int { i - starts[sectionOf(i)] + lead }
  func column(_ i: Int) -> Int { slot(i) % cols }

  func sectionOf(_ i: Int) -> Int { floorIndex(starts, i) }
  func sectionAt(_ y: Double) -> Int { floorIndex(tops, y) }
  func x(_ col: Int) -> Double { Double(rtl ? cols - 1 - col : col) * pitch }
  func left(_ i: Int) -> Double { x(column(i)) }
  /// The column as it stands on screen, 0 on the left.
  func visual(_ col: Int) -> Int { rtl ? cols - 1 - col : col }

  func top(_ i: Int) -> Double {
    let s = sectionOf(i)
    return top(section: s, row: (i - starts[s] + lead) / cols)
  }

  func top(section s: Int, row: Int) -> Double { tops[s] + header + Double(row - hidden) * pitch }

  /// Nearest item to a content point; exact returns -1 for headers and empty cells.
  func at(_ x: Double, _ y: Double, exact: Bool = false) -> Int {
    if index.size == 0 { return -1 }
    let s = sectionAt(y)
    let r = (y - tops[s] - header) / pitch
    let c = visual(Int((x / pitch).rounded(.down)))
    if exact && (r < 0 || c < 0 || c >= cols) { return -1 }
    let i = starts[s] + (max(0, Int(r)) + hidden) * cols + c.clamped(0, cols - 1) - lead
    if exact && (i >= end(s) || i < starts[s]) { return -1 }
    return i.clamped(starts[s], end(s) - 1)
  }

  // MARK: pages

  struct PageSpan: Equatable { let first: Int, until: Int, skip: Int, top: Double }

  /// A block of rows. The first one is cut short by the hidden rows.
  func page(section s: Int, _ b: Int) -> PageSpan {
    let n = rowsPerPage, row = max(b * n, hidden)
    return PageSpan(
      first: max(starts[s], starts[s] + row * cols - lead), until: min(end(s), starts[s] + (b + 1) * n * cols - lead),
      skip: b == 0 ? lead % cols : 0, top: top(section: s, row: row)
    )
  }
}

/// The densities, and how each is laid out: the prototype's numbers (spec 5).
public struct Density: Sendable {
  /// Wanted width of a cell, in points.
  public static let cells: [Double] = [400, 132, 80, 60, 36, 22, 11]
  /// From this level on, whole blocks of rows are one surface.
  public static let paged = 3
  public static let last = cells.count - 1
  public static let initial = 2
  static let groups: [Grouping] = [.day, .day, .day, .month, .month, .year, .year]

  /// Day headings, and gaps between years, instead of one filled grid.
  var headings = false

  /// One unbroken flow: no headings, no half-empty rows.
  func flows(_ l: Int) -> Bool { !headings || (l >= Density.paged && l < Density.last) }
  /// The furthest out, years are blocks with a gap between them: a label would turn up anywhere.
  func gaps(_ l: Int) -> Bool { headings && l == Density.last }
  /// Months and years are chips down the edge.
  func chips(_ l: Int) -> Bool { flows(l) && Density.groups[l] != .day }

  /// As in the system's Photos: one photo to a row at the nearest on a phone, three at the next, so that a pinch on the
  /// middle photo has one to go to, and five at the next. Further out at least two.
  static func columns(_ l: Int, width: Double) -> Int { max(l == 0 ? 1 : 2, Int((width / cells[l]).rounded())) }

  func layout(_ l: Int, _ index: TimelineIndex, width: Double, top: Double, bottom: Double, rtl: Bool, lead: Int) -> GridLayout {
    GridLayout(
      index, width: width, cols: Density.columns(l, width: width), gap: l >= 4 ? 1 : 2,
      group: gaps(l) ? .year : Density.groups[l], header: flows(l) ? 0 : gaps(l) ? 68 : 54, top: top, bottom: bottom, rtl: rtl,
      flow: flows(l), gaps: gaps(l), lead: lead
    )
  }

  /// Pixels of the picture a cell wants: the three sizes thumbnails come in.
  static func tier(_ cell: Double, _ scale: Double) -> Int { cell * scale <= 130 ? 0 : cell * scale <= 400 ? 1 : 2 }
  static func radius(_ cell: Double) -> Double { ((cell - 48) / 60).clamped(0, 1) * 8 }
}
