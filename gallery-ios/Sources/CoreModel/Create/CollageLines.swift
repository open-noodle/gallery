import Foundation

/// The lines between the photos of a grid, which can be moved: the same as the web's `getLines`.
extension Collage {
  /// Where the lines of a grid were moved to, by the id of the line, in parts of the room.
  public typealias Cuts = [String: Double]

  public enum Axis: String, Hashable, Sendable { case x, y }

  /// Moving a line moves every edge on it. A line with a photo across it in the middle comes in several stretches.
  public struct Line: Hashable, Sendable {
    public var id: String
    public var axis: Axis
    /// Where it is, where it was made, and how far it can go, in parts of the room.
    public var at, start, min, max: Double
    /// The room it moves over, in units of the page.
    public var length: Double
    /// The stretch of it with photos on both sides, on the page.
    public var box: Box

    /// Whether another line goes through its middle, where the handles of both would be.
    public func isCrossed(by lines: [Line]) -> Bool {
      let x = box.x + box.width / 2, y = box.y + box.height / 2
      return lines.contains { other in
        if other.axis == axis { return false }
        return axis == .x
          ? abs(other.box.y - y) < 60 && other.box.x <= x && x <= other.box.x + other.box.width
          : abs(other.box.x - x) < 60 && other.box.y <= y && y <= other.box.y + other.box.height
      }
    }
  }

  private static func lineId(_ axis: Axis, _ at: Double) -> String { "\(axis.rawValue)\(Int((at * 100 + 0.5).rounded(.down)))" }
  private static func cut(_ axis: Axis, _ at: Double, _ cuts: Cuts) -> Double { cuts[lineId(axis, at)] ?? at }

  /// The parts of a grid after its lines were moved.
  static func moved(_ parts: [[Double]], _ cuts: Cuts) -> [[Double]] {
    if cuts.isEmpty { return parts }
    return parts.map { part in
      let left = cut(.x, part[0], cuts), top = cut(.y, part[1], cuts)
      return [left, top, cut(.x, part[0] + part[2], cuts) - left, cut(.y, part[1] + part[3], cuts) - top]
    }
  }

  /// A photo keeps at least this part of the room.
  private static let minPart = 0.15

  /// Joins what touches.
  private static func stretches(_ parts: [(from: Double, to: Double)]) -> [(from: Double, to: Double)] {
    var joined: [(from: Double, to: Double)] = []
    for part in parts.sorted(by: { $0.from < $1.from }) {
      if let last = joined.last, part.from <= last.to + 1e-6 {
        joined[joined.count - 1].to = Swift.max(last.to, part.to)
      } else {
        joined.append(part)
      }
    }
    return joined
  }

  /// None in a layout that is not a grid.
  public static func lines(_ layout: Layout, count: Int, page: Page) -> [Line] {
    guard let index = [Layout.grid1, .grid2, .grid3].firstIndex(of: layout) else { return [] }
    let parts = CollageGrids.parts(count, index), now = moved(parts, page.cuts), gap = page.gap, room = page.room
    let down = page.titlePlace == .above ? page.titleBand : 0
    func place(_ part: Double, _ size: Double) -> Double { gap / 2 + part * (size - gap) }
    return [Axis.x, .y].flatMap { axis in
      let along = axis == .x ? 0 : 1, across = 1 - along
      var starts: [Double] = []
      for part in parts where part[along] > 0 && !starts.contains(part[along]) { starts.append(part[along]) }
      return starts.flatMap { start in
        let id = lineId(axis, start)
        let before = now.indices.filter { lineId(axis, parts[$0][along] + parts[$0][along + 2]) == id }.map { now[$0] }
        let after = now.indices.filter { lineId(axis, parts[$0][along]) == id }.map { now[$0] }
        let at = cut(axis, start, page.cuts)
        let low = (before.map { $0[along] }.max() ?? 0) + minPart
        let high = (after.map { $0[along] + $0[along + 2] }.min() ?? 1) - minPart
        return stretches(after.map { ($0[across], $0[across] + $0[across + 2]) }).map { from, to in
          let box = axis == .x
            ? Box(x: place(at, room.width), y: down + place(from, room.height), width: 0, height: (to - from) * (room.height - gap))
            : Box(x: place(from, room.width), y: down + place(at, room.height), width: (to - from) * (room.width - gap), height: 0)
          return Line(
            id: id, axis: axis, at: at, start: start, min: low, max: high, length: (axis == .x ? room.width : room.height) - gap, box: box)
        }
      }
    }
  }
}
