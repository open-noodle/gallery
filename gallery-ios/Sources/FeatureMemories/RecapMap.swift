import CoreAPI
import CoreGraphics
import Foundation

/// Where the places of a recap lie in a box: Mercator, fitted around them, and never closer than about a country.
struct RecapMap {
  let isPacific: Bool
  private let scale: Double
  private let middle: CGPoint
  private let size: CGSize

  init(_ places: [RecapPlace], in size: CGSize, padding: Double = 60) {
    self.size = size
    let longitudes = places.map(\.longitude)
    // Places on both sides of the date line are drawn on one side of it.
    let isPacific = (longitudes.max() ?? 0) - (longitudes.min() ?? 0) > 180 && longitudes.allSatisfy { abs($0) > 90 }
    self.isPacific = isPacific
    let points = places.map { Self.project($0.latitude, $0.longitude, isPacific) }
    let left = points.map(\.x).min() ?? 0.5, right = points.map(\.x).max() ?? 0.5
    let top = points.map(\.y).min() ?? 0.5, bottom = points.map(\.y).max() ?? 0.5
    scale = min(
      max(size.width - 2 * padding, 1) / max(right - left, 0.03), max(size.height - 2 * padding, 1) / max(bottom - top, 0.03))
    middle = CGPoint(x: (left + right) / 2, y: (top + bottom) / 2)
  }

  func point(_ latitude: Double, _ longitude: Double) -> CGPoint {
    let p = Self.project(latitude, longitude, isPacific)
    return CGPoint(x: (p.x - middle.x) * scale + size.width / 2, y: (p.y - middle.y) * scale + size.height / 2)
  }

  func point(_ place: RecapPlace) -> CGPoint { point(place.latitude, place.longitude) }

  private static func project(_ latitude: Double, _ longitude: Double, _ isPacific: Bool) -> CGPoint {
    let lat = min(80, max(-60, latitude)) * .pi / 180
    let x = (isPacific && longitude < 0 ? longitude + 360 : longitude) / 360 + 0.5
    return CGPoint(x: x, y: 0.5 - log(tan(.pi / 4 + lat / 2)) / (2 * .pi))
  }

  /// The coasts. `rings` are flat lists: longitude, latitude, longitude, latitude, …
  func land(_ rings: [[Double]]) -> CGPath {
    let path = CGMutablePath()
    for ring in rings {
      // A coast across the edge of the map would draw a line through all of it.
      let crosses = isPacific && stride(from: 0, to: ring.count - 1, by: 2).contains { ring[$0] < 0 && ring[$0] > -30 }
      for k in stride(from: 0, to: ring.count - 1, by: 2) {
        let at = point(ring[k + 1], crosses && ring[k] < 0 ? ring[k] - 360 : ring[k])
        if k == 0 { path.move(to: at) } else { path.addLine(to: at) }
      }
      path.closeSubpath()
    }
    return path
  }

  /// Whether a place is named on the left of its dot: away from the line home, unless the name would not fit there.
  static func isNamedOnLeft(_ name: String, at: CGPoint, home: CGPoint?, width: Double) -> Bool {
    let room = 12 + Double(name.count) * 8
    let fitsLeft = at.x >= room, fitsRight = at.x + room <= width
    return fitsLeft && (!fitsRight || home.map { at.x < $0.x } ?? false)
  }

  enum Label { case left, right }

  /// On which side of its dot each place is named, the most important place first, or nil where its name would cover another name, another of
  /// these places or home. The same rule as the web's `placeLabels`.
  static func labels(_ places: [(name: String, at: CGPoint)], home: CGPoint?, width: Double) -> [Label?] {
    func dot(_ at: CGPoint) -> CGRect { CGRect(x: at.x - 6, y: at.y - 6, width: 12, height: 12) }
    var names: [CGRect] = []
    return places.enumerated().map { k, place in
      let (name, at) = place
      let taken = names + places.enumerated().filter { $0.offset != k }.map { dot($0.element.at) } + [home].compactMap { $0.map(dot) }
      let first: Label = isNamedOnLeft(name, at: at, home: home, width: width) ? .left : .right
      for side in [first, first == .left ? .right : .left] {
        let length = Double(name.count) * 8
        let box = CGRect(x: side == .left ? at.x - 9 - length : at.x + 9, y: at.y - 8, width: length, height: 16)
        // The first side is the better one even where a long name fits on neither.
        let isInside = side == first || box.minX >= 0 && box.maxX <= width
        guard isInside, !taken.contains(where: box.intersects) else { continue }
        names.append(box)
        return side
      }
      return nil
    }
  }

  /// A line that bows upwards, so there and back again do not cover each other.
  static func way(from a: CGPoint, to b: CGPoint) -> CGPath {
    let path = CGMutablePath()
    path.move(to: a)
    path.addQuadCurve(to: b, control: CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 - hypot(b.x - a.x, b.y - a.y) * 0.18))
    return path
  }

  /// Natural Earth, 1:110m, which is in the public domain. The same file as the web's.
  static let coasts: [[Double]] = {
    guard let url = Bundle.module.url(forResource: "land", withExtension: "json", subdirectory: "Map"), let data = try? Data(contentsOf: url) else { return [] }
    return (try? JSONDecoder().decode([[Double]].self, from: data)) ?? []
  }()
}
