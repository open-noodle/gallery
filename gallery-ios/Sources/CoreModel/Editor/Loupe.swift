import Foundation

/// A magnifier: its middle as parts of the untouched photo, and its radius as part of the photo's long edge.
public struct Loupe: Hashable, Sendable {
  public var x: Double
  public var y: Double
  public var radius: Double
  /// How much larger it shows what is under it.
  public static let zoom = 2.0

  public init(x: Double, y: Double, radius: Double) {
    self.x = x
    self.y = y
    self.radius = radius
  }

  /// Nil for a mark that is none. `width` and `height` are the photo's shape.
  public init?(_ mark: MarkupMark, width: Double, height: Double) {
    guard mark.kind == .magnifier, mark.points.count >= 4 else { return nil }
    let p = mark.points
    self.init(x: p[0], y: p[1], radius: hypot((p[2] - p[0]) * width, (p[3] - p[1]) * height) / max(width, height))
  }

  /// Its middle and its radius in the frame of `view`.
  public func place(in view: MarkupView) -> (middle: MarkupPoint, radius: Double) {
    (view.toFrame(MarkupPoint(x, y)), radius * view.unit * 1000)
  }

  /// Magnifies parts of RGBA pixels, after their colours: `magnify` in `native/crates/native_core/src/markup.rs`, which draws
  /// the saved photo, and `web/src/lib/gallery/edit/magnify.ts`. The shared fixture has the server's own pictures.
  public static func magnify(
    _ pixels: UnsafeMutablePointer<UInt8>, bytesPerRow: Int, width: Int, height: Int, _ loupes: [Loupe], degrees: Double
  ) {
    let view = MarkupView(width: Double(width), height: Double(height), degrees: degrees)
    for loupe in loupes {
      let (middle, radius) = loupe.place(in: view)
      func edge(_ value: Double, _ end: Int) -> Int { Int(min(max(value, 0), Double(end))) }
      let top = edge((middle.y - radius).rounded(.down), height), bottom = edge((middle.y + radius).rounded(.up), height)
      let left = edge((middle.x - radius).rounded(.down), width), right = edge((middle.x + radius).rounded(.up), width)
      guard top < bottom, left < right else { continue }
      // What it shows lies within it; only that is copied, as it is drawn over.
      let first = max(top - 1, 0), last = min(bottom + 1, height)
      let from = max(left - 1, 0), to = min(right + 1, width), line = (to - from) * 4
      var before = [UInt8](repeating: 0, count: (last - first) * line)
      before.withUnsafeMutableBytes { copy in
        for y in first..<last { copy.baseAddress!.advanced(by: (y - first) * line).copyMemory(from: pixels + y * bytesPerRow + from * 4, byteCount: line) }
      }
      before.withUnsafeBufferPointer { before in
        func at(_ x: Int, _ y: Int, _ band: Int) -> Double {
          Double(before[(min(max(y, 0), height - 1) - first) * line + (min(max(x, 0), width - 1) - from) * 4 + band])
        }
        for row in top..<bottom {
          for column in left..<right {
            let dx = Double(column) + 0.5 - middle.x, dy = Double(row) + 0.5 - middle.y
            if dx * dx + dy * dy >= radius * radius { continue }
            let x = middle.x + dx / zoom - 0.5, y = middle.y + dy / zoom - 0.5
            let west = Int(x.rounded(.down)), north = Int(y.rounded(.down)), across = x - Double(west), down = y - Double(north)
            let p = pixels + row * bytesPerRow + column * 4
            for band in 0..<3 {
              let upper = at(west, north, band) * (1 - across) + at(west + 1, north, band) * across
              let lower = at(west, north + 1, band) * (1 - across) + at(west + 1, north + 1, band) * across
              p[band] = UInt8(upper * (1 - down) + lower * down + 0.5)
            }
          }
        }
      }
    }
  }
}
