import Foundation

/// The lines that can lie over a crop (`web/src/lib/gallery/edit/crop-guides.ts`).
public enum CropGuide: String, CaseIterable, Hashable, Sendable {
  case thirds, golden, squares, center, diagonal, triangle, spiral, none

  /// The guides that look different when they are turned over.
  public var canTurn: Bool { self == .triangle || self == .spiral }

  public struct Point: Hashable, Sendable {
    public let x: Double, y: Double
    public init(_ x: Double, _ y: Double) {
      self.x = x
      self.y = y
    }
  }

  public enum Step: Hashable, Sendable {
    case move(Point), line(Point)
    /// A quarter of an ellipse, clockwise. The first of a guide leaves upwards, the next one sideways, and so on in turn.
    case arc(Point)
    case close
  }

  private static let section = 0.618

  private static func line(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double) -> [Step] {
    [.move(Point(x1, y1)), .line(Point(x2, y2))]
  }

  /// Lines across and down at some parts of the crop.
  private static func both(_ w: Double, _ h: Double, _ parts: [Double]) -> [Step] {
    parts.flatMap { line($0 * w, 0, $0 * w, h) + line(0, $0 * h, w, $0 * h) }
  }

  /// This guide on a crop of that size.
  public func steps(width w: Double, height h: Double) -> [Step] {
    guard w > 0, h > 0 else { return [] }
    switch self {
    case .none: return []
    case .thirds: return Self.both(w, h, [1.0 / 3, 2.0 / 3])
    case .golden: return Self.both(w, h, [1 - Self.section, Self.section])
    case .center: return Self.both(w, h, [0.5])
    case .squares:
      // Counted from the middle, so that a horizon in the centre meets a line.
      let side = max(w, h) / 12
      var out: [Step] = []
      var x = (w / 2).truncatingRemainder(dividingBy: side), y = (h / 2).truncatingRemainder(dividingBy: side)
      while x < w {
        out += Self.line(x, 0, x, h)
        x += side
      }
      while y < h {
        out += Self.line(0, y, w, y)
        y += side
      }
      return out
    case .diagonal:
      return Self.line(0, 0, w, h) + Self.line(w, 0, 0, h) + [
        .move(Point(w / 2, 0)), .line(Point(w, h / 2)), .line(Point(w / 2, h)), .line(Point(0, h / 2)), .close,
      ]
    case .triangle:
      // Where a line from the other corners meets the diagonal at a right angle.
      let part = w * w / (w * w + h * h)
      return Self.line(0, h, w, 0) + Self.line(0, 0, (1 - part) * w, part * h) + Self.line(w, h, part * w, (1 - part) * h)
    case .spiral:
      // Stretched to the crop: each quarter turn fills the larger part of what is left.
      let g = Self.section, rest = 1 - g
      var x = 0.0, y = 0.0, across = w, down = h
      var out: [Step] = [.move(Point(0, h))]
      for _ in 0..<2 {
        out.append(.arc(Point(x + across * g, y)))
        x += across * g
        across *= rest
        out.append(.arc(Point(x + across, y + down * g)))
        y += down * g
        down *= rest
        out.append(.arc(Point(x + across * rest, y + down)))
        across *= rest
        out.append(.arc(Point(x, y + down * rest)))
        down *= rest
      }
      return out
    }
  }
}

/// Which guide somebody likes and how it lies, kept on the device.
public struct CropGuideChoice: Hashable, Sendable {
  public var guide: CropGuide
  /// 0 to 3: mirrored across with an odd one, and down from two on. Only some guides show it.
  public var turn: Int

  public init(_ guide: CropGuide = .thirds, turn: Int = 0) {
    self.guide = guide
    self.turn = ((turn % 4) + 4) % 4
  }

  /// What cannot be read, as from a later version, is the default.
  public init(text: String?) {
    let parts = (text ?? "").split(separator: " ")
    self.init(parts.first.flatMap { CropGuide(rawValue: String($0)) } ?? .thirds, turn: parts.last.flatMap { Int($0) } ?? 0)
  }

  public var text: String { "\(guide.rawValue) \(turn)" }

  /// The lines over a crop: thirds only while it is moved, and squares to compare with while the photo is straightened.
  public func shown(isMoving: Bool, isStraightening: Bool) -> CropGuide {
    guard guide == .thirds || guide == .none else { return guide }
    return isStraightening ? .squares : guide == .thirds && isMoving ? .thirds : .none
  }
}
