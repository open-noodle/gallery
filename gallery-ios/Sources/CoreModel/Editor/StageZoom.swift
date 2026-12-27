/// How far the photo is zoomed in the editor, and where to (`StageZoom` of the Android app). The photo as it fits lies in the middle of
/// the stage; places are measured from there, in points.
public struct StageZoom: Equatable, Sendable {
  public static let most = 4.0

  public private(set) var scale = 1.0
  public private(set) var x = 0.0
  public private(set) var y = 0.0

  public init() {}

  public var isZoomed: Bool { scale > 1 }

  /// Two fingers moved apart by `factor` around a place, which stays under them. `photo` is as it fits the `stage`.
  public mutating func pinch(
    _ factor: Double, atX: Double, atY: Double, photo: (width: Double, height: Double), stage: (width: Double, height: Double)
  ) {
    let to = min(max(scale * factor, 1), Self.most), by = to / scale
    scale = to
    x = atX - (atX - x) * by
    y = atY - (atY - y) * by
    keep(photo, stage)
  }

  public mutating func pan(_ dx: Double, _ dy: Double, photo: (width: Double, height: Double), stage: (width: Double, height: Double)) {
    x += dx
    y += dy
    keep(photo, stage)
  }

  /// The photo never leaves an edge of the stage that it could fill, and stays in the middle where it cannot.
  private mutating func keep(_ photo: (width: Double, height: Double), _ stage: (width: Double, height: Double)) {
    let right = max((photo.width * scale - stage.width) / 2, 0), down = max((photo.height * scale - stage.height) / 2, 0)
    x = min(max(x, -right), right)
    y = min(max(y, -down), down)
  }
}
