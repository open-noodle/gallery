import CoreGraphics

enum Group: Int { case day, month, year }

/// Fixed-cell layout. Everything is arithmetic plus a binary search, so any row is O(log sections).
final class GridLayout {
  let lib: Library, width: Double, cols: Int, gap: Double, group: Group, header: Double, rtl: Bool, flow: Bool
  let cell: Double, pitch: Double, bottom: Double
  /// Empty cells before the first photo of a flow, so that a pinched photo can keep its place at another density.
  let lead: Int
  let starts: [Int], tops: [Double], height: Double
  /// Where each day, month or year starts, when they are labels and not sections.
  let marks: [Int]
  /// Headings only between sections: the first one starts straight at the top.
  let gaps: Bool
  /// Where the first photo row begins, or its heading when it has one.
  var first: Double { (tops.first ?? 0) + (gaps ? header : 0) }

  init(_ lib: Library, width: Double, cols: Int, gap: Double, group: Group, header: Double, top: Double, bottom: Double, rtl: Bool, flow: Bool = false, gaps: Bool = false, lead: Int = 0) {
    self.lib = lib
    self.width = width
    self.cols = cols
    self.gap = gap
    self.group = group
    self.header = header
    self.rtl = rtl
    self.flow = flow
    self.gaps = gaps
    self.bottom = bottom
    self.lead = flow ? lead % cols : 0
    cell = (width - gap * Double(cols - 1)) / Double(cols)
    pitch = cell + gap
    var s: [Int] = []
    var last = Int32.min
    for i in 0..<lib.size {
      let k: Int32 = switch group {
      case .day: lib.day[i]
      case .month: lib.month[i]
      case .year: lib.month[i] / 12
      }
      if k != last {
        s.append(i)
        last = k
      }
    }
    marks = flow ? s : []
    if flow { s = lib.size > 0 ? [0] : [] }
    starts = s
    var t: [Double] = []
    t.reserveCapacity(s.count)
    let first = flow ? lead % cols : 0
    var y = gaps ? top - header : top
    for k in 0..<s.count {
      t.append(y)
      let n = (k + 1 < s.count ? s[k + 1] : lib.size) - s[k]
      y += header + Double((n + first + cols - 1) / cols) * pitch
    }
    tops = t
    height = y + bottom
  }

  /// The same grid starting elsewhere in its first row. Cheap: the lists are shared.
  private init(_ o: GridLayout, lead n: Int) {
    lib = o.lib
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
    starts = o.starts
    tops = o.tops
    marks = o.marks
    lead = n
    height = (o.tops.first ?? 0) + Double((o.lib.size + n + o.cols - 1) / o.cols) * o.pitch + o.bottom
  }

  func starting(at n: Int) -> GridLayout { !flow || n == lead ? self : GridLayout(self, lead: n) }

  var sections: Int { starts.count }
  /// The mark an item belongs to, as a range of items.
  func span(_ k: Int) -> Range<Int> { marks[k]..<(k + 1 < marks.count ? marks[k + 1] : lib.size) }
  func markOf(_ i: Int) -> Int { floorIndex(marks, i) }
  func end(_ s: Int) -> Int { s + 1 < starts.count ? starts[s + 1] : lib.size }
  func rows(_ s: Int) -> Int { (end(s) - starts[s] + lead + cols - 1) / cols }
  /// The cell of an item, counted from the start of its section.
  func slot(_ i: Int) -> Int { i - starts[sectionOf(i)] + lead }

  /// Last index whose value is not above v.
  private func floorIndex<T: Comparable>(_ a: [T], _ v: T) -> Int {
    var lo = 0, hi = a.count
    while lo < hi {
      let m = (lo + hi) / 2
      if a[m] <= v { lo = m + 1 } else { hi = m }
    }
    return max(0, lo - 1)
  }

  func sectionOf(_ i: Int) -> Int { floorIndex(starts, i) }
  func sectionAt(_ y: Double) -> Int { floorIndex(tops, y) }
  func x(_ col: Int) -> Double { Double(rtl ? cols - 1 - col : col) * pitch }
  func left(_ i: Int) -> Double { x(slot(i) % cols) }

  func top(_ i: Int) -> Double {
    let s = sectionOf(i)
    return tops[s] + header + Double((i - starts[s] + lead) / cols) * pitch
  }

  /// Nearest item to a content point; exact returns -1 for headers and empty cells.
  func at(_ x: Double, _ y: Double, exact: Bool = false) -> Int {
    if lib.size == 0 { return -1 }
    let s = sectionAt(y)
    let r = (y - tops[s] - header) / pitch
    let v = Int((x / pitch).rounded(.down))
    let c = rtl ? cols - 1 - v : v
    if exact && (r < 0 || c < 0 || c >= cols) { return -1 }
    let i = starts[s] + max(0, Int(r)) * cols + c.clamped(0, cols - 1) - lead
    if exact && (i >= end(s) || i < starts[s]) { return -1 }
    return i.clamped(starts[s], end(s) - 1)
  }
}
