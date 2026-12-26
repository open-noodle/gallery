import Foundation

/// A picture on a face: its middle and width in the distance between the eyes, x towards the right eye and y down the face
/// from between them, and how far it is turned.
public struct LensPart: Hashable, Sendable {
  public let art: LensArt
  public let x: Double, y: Double, width: Double, turn: Double

  init(_ art: LensArt, _ x: Double, _ y: Double, _ width: Double, _ turn: Double = 0) {
    self.art = art
    self.x = x
    self.y = y
    self.width = width
    self.turn = turn
  }
}

/// Lies over the whole photo, once, however many faces have the lens.
public struct LensMood: Hashable, Sendable {
  /// Darkens and colours everything, like a filter in front of the camera.
  public var tint: String?
  /// Lies over everything, which lifts the darkest parts.
  public var haze: String?
  public var hazeOpacity = 0.0
  public var grain = 0.0
  public var hasScratches = false
  /// Evening sun through a blind.
  public var hasBlinds = false
}

/// A part of the photo that is bent: its middle, how far, and how much is shown there across and down the face.
struct LensPull: Hashable, Sendable {
  let x: Double, y: Double, radius: Double, across: Double, down: Double

  init(_ x: Double, _ y: Double, _ radius: Double, _ across: Double, _ down: Double) {
    self.x = x
    self.y = y
    self.radius = radius
    self.across = across
    self.down = down
  }
}

public struct LensSpot: Hashable, Sendable {
  public let x: Double, y: Double, size: Double
  /// Where they are on a face, and how large.
  public static let all = LensList.spots

  init(_ x: Double, _ y: Double, _ size: Double) {
    self.x = x
    self.y = y
    self.size = size
  }
}

/// What sits on a face (`web/src/lib/gallery/edit/lens.ts`). It is drawn on the untouched photo, so it turns and mirrors with it.
public struct Lens: Hashable, Sendable {
  public var parts: [LensPart] = []
  /// Scattered over the face, clear of the eyes and the mouth.
  public var spots: LensArt?
  public var hasBlush = false
  public var mood: LensMood?
  /// Under the face, upright however the head is held.
  public var below: LensArt?
  /// Words instead.
  public var hasText = false
  var bends: [LensPull] = []

  /// It darkens the photo, as a highlighter does.
  public var darkens: Bool { hasBlush || mood?.tint != nil }
}

extension LensId {
  public var lens: Lens { LensList.lenses[self] ?? Lens() }
}

extension LensArt {
  /// Its size and shapes, as `LensList` says.
  public var shapes: String { LensList.art[self] ?? "" }
}

/// Always the same numbers between 0 and 1, so that a lens looks the same each time it is drawn.
public func lensChance(_ i: Int, _ k: Int) -> Double {
  let value = sin(Double(i) * 127.1 + Double(k) * 311.7) * 43758.5
  return value - value.rounded(.down)
}

/// The face under a lens, in the units of the view but on the untouched photo.
public struct LensFace {
  public let x: Double, y: Double
  /// Between the eyes.
  public let size: Double
  public let cosine: Double, sine: Double

  public init(_ mark: MarkupMark, _ view: MarkupView) {
    let p = mark.points.count >= 4 ? mark.points : [0.5, 0.5, 0.5, 0.5]
    let dx = (p[2] - p[0]) * view.width, dy = (p[3] - p[1]) * view.height
    size = max(hypot(dx, dy), 1e-6)
    x = (p[0] + p[2]) / 2 * view.width
    y = (p[1] + p[3]) / 2 * view.height
    cosine = dx / size
    sine = dy / size
  }

  func place(_ right: Double, _ down: Double) -> MarkupPoint {
    MarkupPoint(x + (right * cosine - down * sine) * size, y + (right * sine + down * cosine) * size)
  }

  /// What the selection shows around it, in the frame.
  func box(_ view: MarkupView) -> MarkupBox {
    let p = place(0, 0.35), middle = view.toFrame(MarkupPoint(p.x / view.width, p.y / view.height)), reach = size * 1.7 * view.enlarged
    return MarkupBox(x: middle.x - reach, y: middle.y - reach, width: reach * 2, height: reach * 2)
  }

  /// Under the face as the screen shows it, and always on the photo: where, and what its size is counted in.
  public func below(_ view: MarkupView) -> (place: MarkupPoint, angle: Double, size: Double) {
    let middle = view.toFrame(MarkupPoint(x / view.width, y / view.height))
    let angle = -Double(view.rotation) * .pi / 180, reach = size * view.enlarged * 3
    func within(_ value: Double, _ end: Double) -> Double { min(max(value, end * 0.14), end * 0.86) }
    return (
      MarkupPoint(within(middle.x - sin(angle) * reach, view.width), within(middle.y + cos(angle) * reach, view.height)),
      angle, min(view.width, view.height) * view.enlarged
    )
  }
}

/// A circle of the photo that a lens bends (`MarkupLensBendDto`).
public struct LensBend: Hashable, Sendable {
  /// Parts of the untouched photo: the middle, and the place on the edge towards the right eye.
  public let points: [Double]
  /// How much of what is there is shown in the middle, across the face and down it: 1 changes nothing, less makes it larger.
  public let across: Double, down: Double

  public init(points: [Double], across: Double, down: Double) {
    self.points = points
    self.across = across
    self.down = down
  }

  /// Of one mark on a photo of the view's shape.
  public static func all(_ mark: MarkupMark, _ view: MarkupView) -> [LensBend] {
    guard let pulls = mark.lens?.lens.bends, !pulls.isEmpty else { return [] }
    let face = LensFace(mark, view), strength = mark.opacity / 100
    return pulls.map { pull in
      let middle = face.place(pull.x, pull.y), edge = face.place(pull.x + pull.radius, pull.y)
      return LensBend(
        points: [middle.x / view.width, middle.y / view.height, edge.x / view.width, edge.y / view.height].map(MarkupView.round),
        across: 1 + (pull.across - 1) * strength, down: 1 + (pull.down - 1) * strength)
    }
  }

  /// Bends RGBA pixels, after their colours and before the magnifiers: `bend` in `native/crates/native_core/src/bend.rs`, which
  /// draws the saved photo, and `web/src/lib/gallery/edit/bend.ts`.
  public static func bend(
    _ pixels: UnsafeMutablePointer<UInt8>, bytesPerRow: Int, width: Int, height: Int, _ bends: [LensBend], degrees: Double
  ) {
    let view = MarkupView(width: Double(width), height: Double(height), degrees: degrees)
    for bend in bends where bend.points.count >= 4 {
      let middle = view.toFrame(MarkupPoint(bend.points[0], bend.points[1])), edge = view.toFrame(MarkupPoint(bend.points[2], bend.points[3]))
      let radius = middle.distance(to: edge)
      guard radius >= 1 else { continue }
      let cosine = (edge.x - middle.x) / radius, sine = (edge.y - middle.y) / radius
      func side(_ value: Double, _ end: Int) -> Int { Int(min(max(value, 0), Double(end))) }
      let top = side((middle.y - radius).rounded(.down), height), bottom = side((middle.y + radius).rounded(.up), height)
      let left = side((middle.x - radius).rounded(.down), width), right = side((middle.x + radius).rounded(.up), width)
      guard top < bottom, left < right else { continue }
      // Everything it shows comes from inside the circle, or from the pixel beside it.
      let first = max(top - 1, 0), last = min(bottom + 1, height), from = max(left - 1, 0), to = min(right + 1, width), line = (to - from) * 4
      var before = [UInt8](repeating: 0, count: (last - first) * line)
      before.withUnsafeMutableBytes { copy in
        for y in first..<last { copy.baseAddress!.advanced(by: (y - first) * line).copyMemory(from: pixels + y * bytesPerRow + from * 4, byteCount: line) }
      }
      let across = bend.across, down = bend.down
      before.withUnsafeBufferPointer { before in
        for row in top..<bottom {
          let dy = Double(row) + 0.5 - middle.y
          for column in left..<right {
            let dx = Double(column) + 0.5 - middle.x, away = (dx * dx + dy * dy).squareRoot() / radius
            if away >= 1 { continue }
            let fade = away * away * (3 - 2 * away)
            let along = (dx * cosine + dy * sine) * (across + (1 - across) * fade), beside = (dy * cosine - dx * sine) * (down + (1 - down) * fade)
            let x = middle.x + along * cosine - beside * sine - 0.5, y = middle.y + along * sine + beside * cosine - 0.5
            let west = Int(x.rounded(.down)), north = Int(y.rounded(.down)), partX = x - Double(west), partY = y - Double(north)
            let upper = (min(max(north, first), last - 1) - first) * line, lower = (min(max(north + 1, first), last - 1) - first) * line
            let near = (min(max(west, from), to - 1) - from) * 4, far = (min(max(west + 1, from), to - 1) - from) * 4
            let p = pixels + row * bytesPerRow + column * 4
            for band in 0..<3 {
              let above = Double(before[upper + near + band]) * (1 - partX) + Double(before[upper + far + band]) * partX
              let under = Double(before[lower + near + band]) * (1 - partX) + Double(before[lower + far + band]) * partX
              p[band] = UInt8(above * (1 - partY) + under * partY + 0.5)
            }
          }
        }
      }
    }
  }
}
