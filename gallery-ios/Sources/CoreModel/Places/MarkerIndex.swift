import Foundation

/// Photos too near each other on the screen to be told apart.
public struct MapCluster: Hashable, Sendable {
  /// Of the newest of them, in the markers: its picture stands for all.
  public let newest: Int
  public let count: Int
  /// In the middle of them; a single photo's own place.
  public let at: Coordinate
  /// Where they all are, to show them.
  public let bounds: MapBounds
}

/// Markers by place for any zoom, as Android's `MarkerIndex`: the newest photo that is left takes all that are near it, and so
/// on. A photo's neighbours are the same wherever the map is, and the picture a cluster shows is its newest. One zoom is worked
/// out once, in time that grows with the photos and not with how crowded they are. Nothing is joined across the 180th meridian.
public final class MarkerIndex: @unchecked Sendable {
  public let markers: [MapMarker]
  private let x: [Double]
  private let y: [Double]
  // Guarded: levels are made on first use, from any one thread at a time.
  private let lock = NSLock()
  private var levels: [Int: Level] = [:]
  private var used: [Int] = []

  /// Points of the screen at a whole zoom, and up to twice that before the next. Markers are 52 points wide.
  public static let radius = 44.0
  /// MapLibre counts zoom in tiles of 512 points.
  static let tile = 512.0
  public static let deepest = 20
  static let kept = 4
  static let homeZoom = 6.0
  /// Mercator ends here.
  static let edge = 85.05112878

  public init(_ markers: [MapMarker]) {
    self.markers = markers
    x = markers.map { Self.worldX($0.longitude) }
    y = markers.map { Self.worldY($0.latitude) }
  }

  /// What a map shows at `zoom` within `bounds`, and a little around it, the newest first.
  public func clusters(in bounds: MapBounds, zoom: Double) -> [MapCluster] {
    let level = level(zoom)
    let reach = level.radius
    let west = Self.worldX(bounds.west) - reach, east = Self.worldX(bounds.east) + reach
    let north = Self.worldY(bounds.north) - reach, south = Self.worldY(bounds.south) + reach
    var out: [MapCluster] = []
    for i in 0..<level.size {
      let cx = level.x[i], cy = level.y[i]
      guard cy >= north, cy <= south else { continue }
      let inside = bounds.crossesAntimeridian ? !(cx < west && cx > east) : cx >= west && cx <= east
      if inside { out.append(level.cluster(i, markers)) }
    }
    return out
  }

  /// Where most of the viewer's own photos are, as far as half a country around: the middle of it. Nil when none has a place.
  public func home() -> Coordinate? {
    let own = markers.filter(\.isOwn)
    guard !own.isEmpty else { return nil }
    let level = MarkerIndex(own).level(Self.homeZoom)
    // Of two with as many, the one with the newest photo, which comes first.
    var best = 0
    for i in 1..<max(level.size, 1) where level.counts[i] > level.counts[best] { best = i }
    return level.cluster(best, own).at
  }

  /// Where all of them are; nil without any.
  public var bounds: MapBounds? {
    guard !markers.isEmpty else { return nil }
    var b = MapBounds(south: 90, west: 180, north: -90, east: -180)
    for m in markers {
      b.south = min(b.south, m.latitude)
      b.north = max(b.north, m.latitude)
      b.west = min(b.west, m.longitude)
      b.east = max(b.east, m.longitude)
    }
    return b
  }

  private func level(_ zoom: Double) -> Level {
    let at = min(max(Int(zoom.isFinite ? zoom.rounded(.down) : 0), 0), Self.deepest)
    lock.lock()
    defer { lock.unlock() }
    if let found = levels[at] {
      used.removeAll { $0 == at }
      used.append(at)
      return found
    }
    let made = Level(radius: Self.radius / (Self.tile * Double(1 << at)), x: x, y: y, markers: markers)
    levels[at] = made
    used.append(at)
    if used.count > Self.kept { levels[used.removeFirst()] = nil }
    return made
  }

  /// 0 to 1 from west to east.
  public static func worldX(_ longitude: Double) -> Double { (longitude + 180) / 360 }

  /// 0 to 1 from north to south, as Mercator has it.
  public static func worldY(_ latitude: Double) -> Double {
    let sine = sin(min(max(latitude, -edge), edge) * .pi / 180)
    return 0.5 - log((1 + sine) / (1 - sine)) / (4 * .pi)
  }

  public static func longitude(_ x: Double) -> Double { x * 360 - 180 }
  public static func latitude(_ y: Double) -> Double { 360 / .pi * atan(exp((0.5 - y) * 2 * .pi)) - 90 }

  private final class Level {
    let radius: Double
    var size = 0
    var x: [Double] = []
    var y: [Double] = []
    var counts: [Int] = []
    var newest: [Int] = []
    var edges: [MapBounds] = []

    init(radius: Double, x px: [Double], y py: [Double], markers: [MapMarker]) {
      self.radius = radius
      let cells = Cells(radius: radius, x: px, y: py)
      for i in 0..<markers.count where !cells.isTaken(i) {
        var count = 0, sumX = 0.0, sumY = 0.0
        var b = MapBounds(south: 90, west: 180, north: -90, east: -180)
        cells.take(i) { one in
          count += 1
          sumX += px[one]
          sumY += py[one]
          let m = markers[one]
          b.south = min(b.south, m.latitude)
          b.north = max(b.north, m.latitude)
          b.west = min(b.west, m.longitude)
          b.east = max(b.east, m.longitude)
        }
        newest.append(i)
        counts.append(count)
        x.append(sumX / Double(count))
        y.append(sumY / Double(count))
        edges.append(b)
        size += 1
      }
    }

    func cluster(_ i: Int, _ markers: [MapMarker]) -> MapCluster {
      let at = counts[i] == 1
        ? markers[newest[i]].coordinate
        : Coordinate(latitude: MarkerIndex.latitude(y[i]), longitude: MarkerIndex.longitude(x[i]))
      return MapCluster(newest: newest[i], count: counts[i], at: at, bounds: edges[i])
    }
  }

  /// Points by squares as wide as the radius, so that what is near one is in the nine around it. Those taken leave them.
  private final class Cells {
    let radius: Double
    let x: [Double], y: [Double]
    let across: Int64
    var heads: [Int64: Int] = [:]
    var next: [Int]
    var taken: [Bool]

    init(radius: Double, x: [Double], y: [Double]) {
      self.radius = radius
      self.x = x
      self.y = y
      across = Int64((1 / radius).rounded(.down)) + 3
      next = Array(repeating: -1, count: x.count)
      taken = Array(repeating: false, count: x.count)
      heads.reserveCapacity(x.count)
      for i in stride(from: x.count - 1, through: 0, by: -1) {
        let cell = cell(column(i), row(i))
        next[i] = heads[cell] ?? -1
        heads[cell] = i
      }
    }

    func isTaken(_ i: Int) -> Bool { taken[i] }

    func take(_ center: Int, _ each: (Int) -> Void) {
      let c0 = column(center), r0 = row(center), px = x[center], py = y[center]
      for r in (r0 - 1)...(r0 + 1) {
        for c in (c0 - 1)...(c0 + 1) {
          let key = cell(c, r)
          var before = -1
          var one = heads[key] ?? -1
          while one >= 0 {
            let after = next[one]
            let dx = x[one] - px, dy = y[one] - py
            if dx * dx + dy * dy <= radius * radius {
              taken[one] = true
              if before < 0 { heads[key] = after } else { next[before] = after }
              each(one)
            } else {
              before = one
            }
            one = after
          }
        }
      }
    }

    private func column(_ i: Int) -> Int64 { Int64((x[i] / radius).rounded(.down)) + 1 }
    private func row(_ i: Int) -> Int64 { Int64((y[i] / radius).rounded(.down)) + 1 }
    private func cell(_ column: Int64, _ row: Int64) -> Int64 { row &* across &+ column }
  }
}
