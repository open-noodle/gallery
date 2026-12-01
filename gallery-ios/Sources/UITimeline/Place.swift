import CoreModel

/// Where the grid stands, in terms that survive a new snapshot: a photo, and how far its top is below the top of the view.
public struct GridPlace: Hashable, Codable, Sendable {
  public let key: RowKey
  public let y: Double
  public init(key: RowKey, y: Double) {
    self.key = key
    self.y = y
  }
}

/// What a new snapshot does to the place: the photo that is held, where the list has to start for it to keep its cell, and
/// the offset that keeps it on its spot. Pure, so it is tested without a screen.
struct Place: Equatable {
  /// Where a photo went. `oldPosition` is the photo itself, or its nearest neighbor that is still there.
  struct Survivor: Equatable { let position: Int, oldPosition: Int, found: Bool }

  /// How far to look for a neighbor. Beyond it the day decides.
  static let reach = 400

  /// The photo, or the next one that is still there, or the one before, or the same day, or the same part of the list.
  static func survivor(of i: Int, _ old: TimelineIndex, _ new: TimelineIndex) -> Survivor {
    guard new.size > 0 else { return Survivor(position: 0, oldPosition: i, found: false) }
    guard old.size > 0 else { return Survivor(position: 0, oldPosition: 0, found: false) }
    let i = i.clamped(0, old.size - 1)
    for k in i..<min(old.size, i + reach) {
      if let n = new.find(old.key(k)) { return Survivor(position: n, oldPosition: k, found: true) }
    }
    for k in stride(from: i - 1, through: max(0, i - reach), by: -1) {
      if let n = new.find(old.key(k)) { return Survivor(position: n, oldPosition: k, found: true) }
    }
    // Nothing near is left: what was taken that day, or the next day that has anything.
    let d = old.day(i)
    if new.day(0) >= new.day(new.size - 1), let s = new.dayStarts.firstIndex(where: { new.day($0) <= d }) {
      let p = new.dayStarts[s], end = s + 1 < new.dayStarts.count ? new.dayStarts[s + 1] : new.size
      let into = new.day(p) == d ? i - old.dayStarts[floorIndex(old.dayStarts, i)] : 0
      return Survivor(position: min(p + into, end - 1), oldPosition: i, found: false)
    }
    return Survivor(position: min(new.size - 1, i * new.size / old.size), oldPosition: i, found: false)
  }

  /// Nil at the very top, which stays the top.
  let held: RowKey?
  let lead: Int
  let offset: Double

  /// A photo whose date was changed leaves; following it would take the whole screen along. When it moved more than `far`
  /// against the photos after it, the first of those that did not is held.
  private static func steady(_ at: Int, _ old: TimelineIndex, _ new: TimelineIndex, _ far: Int) -> Int {
    var moved: [(Int, Int)] = []
    for k in at..<min(old.size, at + 24) {
      if let n = new.find(old.key(k)) { moved.append((k, n - k)) }
      if moved.count == 9 { break }
    }
    guard let first = moved.first, first.0 == at, moved.count > 2 else { return at }
    let middle = moved.map(\.1).sorted()[moved.count / 2]
    return abs(first.1 - middle) <= far ? at : moved.first { abs($0.1 - middle) <= far }?.0 ?? at
  }

  /// `prefer` is a photo on screen that matters more than the first one: the one open, held or focused.
  static func plan(
    _ old: GridLayout, _ index: TimelineIndex, offset: Double, head: Double, height: Double, prefer: RowKey? = nil,
    make: (_ lead: Int) -> GridLayout
  ) -> Place {
    let was = old.index
    func range(_ g: GridLayout) -> Double { max(0, g.height - height) }
    guard offset > 1, was.size > 0, index.size > 0 else {
      let g = make(0)
      return Place(held: nil, lead: 0, offset: offset > 1 ? min(offset, range(g)) : offset)
    }
    var at = old.at(0, offset + head)
    if let p = prefer, let i = was.find(p), index.find(p) != nil, old.top(i) - offset > -old.cell, old.top(i) - offset < height {
      at = i
    } else {
      at = steady(at, was, index, old.cols * 2)
    }
    let s = survivor(of: at, was, index)
    // A neighbor from further down moves up into the place of what went; one from the same row or above stays put.
    let up = old.top(s.oldPosition) > old.top(at)
    let cell = up ? at : s.oldPosition
    let y = old.top(cell) - offset
    // With the first row on screen, one that starts half-way would be seen.
    let showing = offset + head < old.first + old.pitch
    let g = make(old.flow && !showing ? old.lead + cell - s.position : 0)
    var to = g.top(s.position) - y
    // Stretched past an end it stays stretched; otherwise it stays inside.
    let past = offset - range(old)
    to = past > 0 ? range(g) + past : to.clamped(0, range(g))
    return Place(held: index.key(s.position), lead: g.lead, offset: to)
  }
}
