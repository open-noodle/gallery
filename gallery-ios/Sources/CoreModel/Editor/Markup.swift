import Foundation

/// What can be drawn on a photo, with the server's names (`MarkupKind`).
public enum MarkupKind: String, CaseIterable, Hashable, Sendable {
  case pen, highlighter, pencil, line, arrow, box, oval, star, bubble, text, signature, magnifier

  public var isFreehand: Bool { self == .pen || self == .highlighter || self == .pencil }
  /// Between two ends, or drawn by hand: every point of it turns with the photo. The others keep their shape.
  public var isLine: Bool { isFreehand || self == .line || self == .arrow }
  /// It has a right way up.
  public var isUpright: Bool { self == .text || self == .star || self == .bubble || self == .signature }
  public var canBeFilled: Bool { [.box, .oval, .star, .bubble, .text].contains(self) }
}

public enum MarkupFont: String, CaseIterable, Hashable, Sendable { case plain, round, serif, hand, typed }

/// One line, shape or text on a photo (`MarkupMarkDto`).
public struct MarkupMark: Hashable, Sendable {
  public var kind: MarkupKind
  /// `#rrggbb`, in lower case.
  public var color: String
  /// How thick its lines are, or how large a text is, in thousandths of the photo's long edge.
  public var width: Double
  /// 1 to 100.
  public var opacity: Double
  /// Places as parts of the untouched photo: x, y, x, y. All of a line drawn by hand; two ends; two opposite corners; the
  /// middle of a text; the middle of a magnifier and a place on its edge.
  public var points: [Double]
  public var text: String?
  public var font: MarkupFont?
  /// A shape is filled, or a text has a background.
  public var filled: Bool
  /// The lines of a signature, as parts of its box.
  public var strokes: [[Double]]?

  public init(
    _ kind: MarkupKind, points: [Double], color: String = MarkupColor.red.hex, width: Double = 8, opacity: Double = 100,
    text: String? = nil, font: MarkupFont? = nil, filled: Bool = false, strokes: [[Double]]? = nil
  ) {
    self.kind = kind
    self.color = color
    self.width = width
    self.opacity = opacity
    self.points = points
    self.text = text
    self.font = font
    self.filled = filled
    self.strokes = strokes
  }

  /// The server takes this many numbers for one line.
  static let mostNumbers = 4000

  /// Adds a place to a line. One that has all the places it may have keeps every other of them.
  static func extended(_ points: [Double], by place: MarkupPoint) -> [Double] {
    let kept = points.count + 2 > mostNumbers ? places(points).enumerated().filter { $0.offset % 2 == 0 }.flatMap { [$0.element.x, $0.element.y] } : points
    return kept + [place.x, place.y]
  }

  public static func places(_ points: [Double]) -> [MarkupPoint] {
    (0..<(points.count / 2)).map { MarkupPoint(points[$0 * 2], points[$0 * 2 + 1]) }
  }
}

/// The colours that are offered; any other can be mixed.
public enum MarkupColor: String, CaseIterable, Hashable, Sendable {
  case red, orange, yellow, green, blue, purple, white, black

  public var hex: String {
    switch self {
    case .red: "#e5383b"
    case .orange: "#f77f00"
    case .yellow: "#ffd23f"
    case .green: "#2fa84f"
    case .blue: "#1d7afc"
    case .purple: "#8a4fff"
    case .white: "#ffffff"
    case .black: "#111111"
    }
  }

  /// Red, green and blue of `#rrggbb`, 0 to 255; black for what is none.
  public static func parts(_ hex: String) -> (red: Double, green: Double, blue: Double) {
    let value = Int(hex.dropFirst(), radix: 16) ?? 0
    return (Double(value >> 16 & 255), Double(value >> 8 & 255), Double(value & 255))
  }

  /// White writing can be read on it.
  public static func isDark(_ hex: String) -> Bool {
    let c = parts(hex)
    return c.red * 0.3 + c.green * 0.59 + c.blue * 0.11 < 150
  }
}

public struct MarkupPoint: Hashable, Sendable {
  public var x: Double
  public var y: Double
  public init(_ x: Double, _ y: Double) {
    self.x = x
    self.y = y
  }

  func distance(to other: MarkupPoint) -> Double { hypot(x - other.x, y - other.y) }
}

public struct MarkupBox: Hashable, Sendable {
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
}

/// The frame a drawing is made in (`View` of `web/src/lib/gallery/edit/markup.ts`): the photo as the editor shows it,
/// straightened and mirrored but before its quarter turns. The shared fixture `markup/markup.json` holds both to the same places.
public struct MarkupView: Hashable, Sendable {
  /// In the units it is drawn in.
  public var width: Double
  public var height: Double
  public var degrees: Double
  public var mirrorsAcross: Bool
  public var mirrorsDown: Bool
  /// The quarter turns that come after the frame, in degrees: writing is upright once they are made.
  public var rotation: Int
  private let zoom: Double, cosine: Double, sine: Double

  public init(width: Double, height: Double, degrees: Double = 0, mirrorsAcross: Bool = false, mirrorsDown: Bool = false, rotation: Int = 0) {
    self.width = width
    self.height = height
    self.degrees = degrees
    self.mirrorsAcross = mirrorsAcross
    self.mirrorsDown = mirrorsDown
    self.rotation = rotation
    zoom = Straighten.zoom(width: width, height: height, degrees: degrees)
    cosine = cos(degrees * .pi / 180)
    sine = sin(degrees * .pi / 180)
  }

  public init(width: Double, height: Double, degrees: Double, turn: Turn) {
    self.init(width: width, height: height, degrees: degrees, mirrorsAcross: turn.mirrored, rotation: turn.quarterTurns * 90)
  }

  public var isSideways: Bool { rotation % 180 != 0 }

  /// A thousandth of the photo's long edge, in the frame: what a thickness is counted in.
  public var unit: Double { max(width, height) * zoom / 1000 }

  /// Where a place of the photo is in the frame.
  public func toFrame(_ place: MarkupPoint) -> MarkupPoint {
    let dx = (place.x - 0.5) * width, dy = (place.y - 0.5) * height
    let x = (cosine * dx - sine * dy) * zoom + width / 2, y = (sine * dx + cosine * dy) * zoom + height / 2
    return MarkupPoint(mirrorsAcross ? width - x : x, mirrorsDown ? height - y : y)
  }

  /// The transform (a, b, c, d, x, y) that draws the frame on a picture of the whole untouched photo, `across` pixels wide.
  public func photoMatrix(across: Double) -> [Double] {
    let scale = across / width, flipX = mirrorsAcross ? -1.0 : 1, flipY = mirrorsDown ? -1.0 : 1
    let left = mirrorsAcross ? width / 2 : -width / 2, top = mirrorsDown ? height / 2 : -height / 2
    return [
      cosine / zoom * flipX * scale, -sine / zoom * flipX * scale, sine / zoom * flipY * scale, cosine / zoom * flipY * scale,
      ((cosine * left + sine * top) / zoom + width / 2) * scale, ((cosine * top - sine * left) / zoom + height / 2) * scale,
    ]
  }

  /// The place of the photo that is there in the frame.
  public func toPhoto(_ point: MarkupPoint) -> MarkupPoint {
    let m = photoMatrix(across: width)
    return MarkupPoint(
      Self.round((m[0] * point.x + m[2] * point.y + m[4]) / width), Self.round((m[1] * point.x + m[3] * point.y + m[5]) / height))
  }

  /// The points of a mark with two opposite corners, for a box in the frame.
  public func corners(_ box: MarkupBox) -> [Double] {
    let middle = toPhoto(MarkupPoint(box.x + box.width / 2, box.y + box.height / 2))
    let across = abs(box.width) / 2 / zoom / width, down = abs(box.height) / 2 / zoom / height
    return [middle.x - across, middle.y - down, middle.x + across, middle.y + down].map(Self.round)
  }

  private static func round(_ value: Double) -> Double { webRound(min(max(value, -4), 5) * 100_000) / 100_000 }

  var enlarged: Double { zoom }
}

/// The frame with what is needed to know how large a text is.
public struct MarkupCanvas: Sendable {
  /// How wide a line of text is, in a font of so many units.
  public typealias Measure = @Sendable (_ text: String, _ font: MarkupFont, _ size: Double) -> Double
  public static let lineHeight = 1.2

  public let view: MarkupView
  public let measure: Measure

  public init(_ view: MarkupView, measure: @escaping Measure) {
    self.view = view
    self.measure = measure
  }

  /// How much room a text takes, upright.
  public func textSize(_ mark: MarkupMark) -> (width: Double, height: Double) {
    let size = mark.width * view.unit, lines = (mark.text ?? "").split(separator: "\n", omittingEmptySubsequences: false)
    return (lines.map { measure(String($0), mark.font ?? .plain, size) }.max() ?? 0, Double(max(lines.count, 1)) * size * Self.lineHeight)
  }

  /// What a mark covers in the frame, without the thickness of its lines.
  public func box(_ mark: MarkupMark) -> MarkupBox {
    let points = MarkupMark.places(mark.points)
    guard let first = points.first else { return MarkupBox(x: 0, y: 0, width: 0, height: 0) }
    if mark.kind.isLine {
      let places = points.map(view.toFrame), xs = places.map(\.x), ys = places.map(\.y)
      return MarkupBox(x: xs.min()!, y: ys.min()!, width: xs.max()! - xs.min()!, height: ys.max()! - ys.min()!)
    }
    let other = points.count > 1 ? points[1] : first
    var middle = view.toFrame(MarkupPoint((first.x + other.x) / 2, (first.y + other.y) / 2))
    var width = abs(other.x - first.x) * view.width * view.enlarged, height = abs(other.y - first.y) * view.height * view.enlarged
    switch mark.kind {
    case .text:
      (width, height) = textSize(mark)
      if view.isSideways { (width, height) = (height, width) }
    case .magnifier:
      middle = view.toFrame(first)
      width = 2 * hypot(width, height)
      height = width
    default: break
    }
    return MarkupBox(x: middle.x - width / 2, y: middle.y - height / 2, width: width, height: height)
  }

  /// The highest mark at a place of the frame, or nearer to it than `slack`.
  public func index(of marks: [MarkupMark], at point: MarkupPoint, slack: Double) -> Int? {
    marks.lastIndex { isOn($0, point, slack) }
  }

  private func isOn(_ mark: MarkupMark, _ p: MarkupPoint, _ slack: Double) -> Bool {
    if !mark.kind.isLine {
      let b = box(mark)
      return p.x > b.x - slack && p.x < b.x + b.width + slack && p.y > b.y - slack && p.y < b.y + b.height + slack
    }
    let reach = mark.width * view.unit / 2 + slack
    let points = MarkupMark.places(mark.points).map(view.toFrame)
    return points.indices.contains { i in
      let from = points[i], to = i + 1 < points.count ? points[i + 1] : from
      let dx = to.x - from.x, dy = to.y - from.y, length = dx * dx + dy * dy
      let along = length == 0 ? 0 : ((p.x - from.x) * dx + (p.y - from.y) * dy) / length
      let near = min(max(along, 0), 1)
      return hypot(from.x + near * dx - p.x, from.y + near * dy - p.y) < reach
    }
  }
}

/// The neat shape that a line drawn by hand looks like.
public struct NeatShape: Hashable, Sendable {
  public let kind: MarkupKind
  public let from: MarkupPoint
  public let to: MarkupPoint

  /// Nil when it looks like none.
  public init?(_ points: [MarkupPoint]) {
    guard points.count > 2, let start = points.first, let end = points.last else { return nil }
    let xs = points.map(\.x), ys = points.map(\.y)
    let left = xs.min()!, top = ys.min()!, right = xs.max()!, bottom = ys.max()!
    let size = hypot(right - left, bottom - top)
    if size < 24 { return nil }

    if start.distance(to: end) < size * 0.25 {
      var area = 0.0
      for (i, p) in points.enumerated() {
        let next = points[(i + 1) % points.count]
        area += p.x * next.y - next.x * p.y
      }
      let whole = (right - left) * (bottom - top)
      let share = abs(area / 2) / (whole == 0 ? 1 : whole)
      // Something that folds back on itself, like a crossed out word, is no shape.
      if share < 0.5 { return nil }
      // A circle fills 79% of the box around it.
      self.init(share > 0.87 ? .box : .oval, MarkupPoint(left, top), MarkupPoint(right, bottom))
      return
    }

    var tip = 0
    for (i, p) in points.enumerated() where start.distance(to: p) > start.distance(to: points[tip]) { tip = i }
    let far = points[tip], length = start.distance(to: far)
    let strays = points[..<tip].contains { p in
      abs((far.x - start.x) * (start.y - p.y) - (start.x - p.x) * (far.y - start.y)) / length > length * 0.12
    }
    if strays { return nil }
    // The head of an arrow goes back from its tip.
    let hasHead = tip < points.count - 1 && far.distance(to: end) > size * 0.05
    self.init(hasHead ? .arrow : .line, start, far)
  }

  private init(_ kind: MarkupKind, _ from: MarkupPoint, _ to: MarkupPoint) {
    self.kind = kind
    self.from = from
    self.to = to
  }
}

extension MarkupView {
  /// The middle of `region`, or a place near it, as the screen shows it, where nothing that was added lies yet (`freePlace` of the
  /// web): one row further down, a little further to the right, then other columns.
  public func freePlace(among marks: [MarkupMark], in region: MarkupBox) -> MarkupPoint {
    let size = min(region.width, region.height), middle = MarkupPoint(region.x + region.width / 2, region.y + region.height / 2)
    let taken: [MarkupPoint] = marks.compactMap { mark in
      let places = MarkupMark.places(mark.points)
      guard !mark.kind.isFreehand, let first = places.first else { return nil }
      guard mark.kind != .magnifier, places.count > 1 else { return toFrame(first) }
      return toFrame(MarkupPoint((first.x + places[1].x) / 2, (first.y + places[1].y) / 2))
    }
    let angle = -Double(rotation) * .pi / 180
    for column in [0.0, 1, -1] {
      for row in [0.0, 1, 2, -1, -2] {
        let right = (column * 0.18 + row * 0.06) * size, down = row * 0.15 * size
        let place = MarkupPoint(middle.x + cos(angle) * right - sin(angle) * down, middle.y + sin(angle) * right + cos(angle) * down)
        if taken.allSatisfy({ $0.distance(to: place) >= size * 0.05 }) { return place }
      }
    }
    return middle
  }
}
