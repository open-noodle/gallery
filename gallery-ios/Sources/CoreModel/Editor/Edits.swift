/// Immich's photo edits (34): what `GET /assets/{id}/edits` says and `PUT` takes. The server applies a crop first, in the
/// photo's own pixels after its EXIF orientation, then the rotations and mirrors in their order (`server/src/utils/transform.ts`).
public enum AssetEdit: Hashable, Sendable {
  case crop(PixelRect)
  /// Clockwise on screen, 90, 180 or 270.
  case rotate(Int)
  case mirror(MirrorAxis)
}

/// `horizontal` swaps left and right, `vertical` top and bottom, as the server's face boxes show (`transform.spec.ts`).
public enum MirrorAxis: String, Hashable, Sendable { case horizontal, vertical }

public struct PixelRect: Hashable, Sendable {
  public var x: Int
  public var y: Int
  public var width: Int
  public var height: Int
  public init(x: Int, y: Int, width: Int, height: Int) {
    self.x = x
    self.y = y
    self.width = width
    self.height = height
  }
}

/// The edits of a photo as the server holds them. One of an action this app does not know is never sent back: the server
/// replaces the whole list, so the transform tools are off for such a photo (34.0).
public struct EditList: Hashable, Sendable {
  public var edits: [AssetEdit]
  public var hasUnknown: Bool
  public init(_ edits: [AssetEdit], hasUnknown: Bool = false) {
    self.edits = edits
    self.hasUnknown = hasUnknown
  }
}

/// A photo's size after its EXIF orientation, which is what crops count in (`getDimensions` on the server).
public struct PixelSize: Hashable, Sendable {
  public var width: Int
  public var height: Int
  public init(width: Int, height: Int) {
    self.width = width
    self.height = height
  }

  /// From the file's size and its EXIF orientation: 5 to 8 lie on their side.
  public init(exifWidth: Int, exifHeight: Int, orientation: String?) {
    let sideways = ["5", "6", "7", "8"].contains(orientation ?? "")
    self.init(width: sideways ? exifHeight : exifWidth, height: sideways ? exifWidth : exifHeight)
  }

  public var isEmpty: Bool { width <= 0 || height <= 0 }
}

/// Where a photo is turned to: one of the eight ways a rectangle can lie. A mirror left to right first, then quarter turns
/// clockwise, which every list of rotations and mirrors comes down to, and what is sent back.
public struct Turn: Hashable, Sendable {
  public private(set) var quarterTurns: Int
  public private(set) var mirrored: Bool

  public init(quarterTurns: Int = 0, mirrored: Bool = false) {
    self.quarterTurns = ((quarterTurns % 4) + 4) % 4
    self.mirrored = mirrored
  }

  public static let none = Turn()

  /// The rotations and mirrors of `edits`, in their order; a crop does not turn.
  public init(_ edits: [AssetEdit]) {
    var m = Matrix.identity
    for edit in edits {
      switch edit {
      case let .rotate(angle): m = Matrix.rotation(angle / 90) * m
      case let .mirror(axis): m = (axis == .horizontal ? Matrix.flipX : Matrix.flipY) * m
      case .crop: break
      }
    }
    self.init(m)
  }

  init(_ m: Matrix) {
    // A mirror has a determinant of -1; taking it away leaves a rotation.
    let mirrored = m.a * m.d - m.b * m.c < 0
    let r = mirrored ? m * Matrix.flipX : m
    let turns = (0..<4).first { Matrix.rotation($0) == r } ?? 0
    self.init(quarterTurns: turns, mirrored: mirrored)
  }

  var matrix: Matrix { Matrix.rotation(quarterTurns) * (mirrored ? Matrix.flipX : Matrix.identity) }

  /// Turned further, as the photo is seen now.
  public func rotated(quarterTurns: Int) -> Turn { Turn(Matrix.rotation(quarterTurns) * matrix) }
  /// Mirrored as the photo is seen now: left to right is still left to right after a quarter turn.
  public func flipped(_ axis: MirrorAxis) -> Turn { Turn((axis == .horizontal ? Matrix.flipX : Matrix.flipY) * matrix) }

  /// The sides trade places.
  public var isSideways: Bool { quarterTurns % 2 == 1 }

  /// What is sent: the mirror, then the rotation, each only when there is one.
  public var edits: [AssetEdit] {
    (mirrored ? [.mirror(.horizontal)] : []) + (quarterTurns == 0 ? [] : [.rotate(quarterTurns * 90)])
  }

  /// A point of the unturned photo, 0 to 1 on each side, as it is seen turned (0 to 1 on the turned sides).
  public func apply(_ p: UnitPoint2) -> UnitPoint2 { map(matrix, p) }
  /// The other way.
  public func undo(_ p: UnitPoint2) -> UnitPoint2 { map(matrix.inverse, p) }

  public func apply(_ r: UnitRect) -> UnitRect { UnitRect(corners: apply(r.origin), apply(r.end)) }
  public func undo(_ r: UnitRect) -> UnitRect { UnitRect(corners: undo(r.origin), undo(r.end)) }

  private func map(_ m: Matrix, _ p: UnitPoint2) -> UnitPoint2 {
    let x = p.x - 0.5, y = p.y - 0.5
    return UnitPoint2(x: Double(m.a) * x + Double(m.b) * y + 0.5, y: Double(m.c) * x + Double(m.d) * y + 0.5)
  }
}

/// A whole-number 2x2 matrix on y-down coordinates: (x, y) to (a x + b y, c x + d y).
struct Matrix: Hashable {
  var a, b, c, d: Int
  static let identity = Matrix(a: 1, b: 0, c: 0, d: 1)
  /// Clockwise on screen, as the server's `rotate()` turns points.
  static let quarter = Matrix(a: 0, b: -1, c: 1, d: 0)
  static let flipX = Matrix(a: -1, b: 0, c: 0, d: 1)
  static let flipY = Matrix(a: 1, b: 0, c: 0, d: -1)

  static func rotation(_ quarters: Int) -> Matrix {
    (0..<(((quarters % 4) + 4) % 4)).reduce(identity) { m, _ in quarter * m }
  }

  static func * (l: Matrix, r: Matrix) -> Matrix {
    Matrix(a: l.a * r.a + l.b * r.c, b: l.a * r.b + l.b * r.d, c: l.c * r.a + l.d * r.c, d: l.c * r.b + l.d * r.d)
  }

  /// Every one of these is its own inverse's transpose.
  var inverse: Matrix { Matrix(a: a, b: c, c: b, d: d) }
}

public struct UnitPoint2: Hashable, Sendable {
  public var x: Double
  public var y: Double
  public init(x: Double, y: Double) {
    self.x = x
    self.y = y
  }
}

/// A rectangle on a photo, 0 to 1 on each side.
public struct UnitRect: Hashable, Sendable {
  public var x: Double
  public var y: Double
  public var width: Double
  public var height: Double

  public init(x: Double, y: Double, width: Double, height: Double) {
    self.x = x
    self.y = y
    self.width = width
    self.height = height
  }

  init(corners a: UnitPoint2, _ b: UnitPoint2) {
    self.init(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(a.x - b.x), height: abs(a.y - b.y))
  }

  public static let whole = UnitRect(x: 0, y: 0, width: 1, height: 1)
  public var origin: UnitPoint2 { UnitPoint2(x: x, y: y) }
  public var end: UnitPoint2 { UnitPoint2(x: x + width, y: y + height) }
  public var midX: Double { x + width / 2 }
  public var midY: Double { y + height / 2 }
}
