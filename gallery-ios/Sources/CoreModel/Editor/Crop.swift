/// The crop shapes Flutter offers (`aspect_ratios.dart`), in its order.
public enum CropRatio: Hashable, Sendable, CaseIterable {
  case free, original
  case r1x1, r16x9, r3x2, r7x5, r4x3, r9x16, r2x3, r5x7, r3x4

  /// Width over height; nil for free and for the photo's own.
  public var parts: (Int, Int)? {
    switch self {
    case .free, .original: nil
    case .r1x1: (1, 1)
    case .r16x9: (16, 9)
    case .r3x2: (3, 2)
    case .r7x5: (7, 5)
    case .r4x3: (4, 3)
    case .r9x16: (9, 16)
    case .r2x3: (2, 3)
    case .r5x7: (5, 7)
    case .r3x4: (3, 4)
    }
  }

  /// The same shape lying on its other side, which a quarter turn makes of it.
  public var flipped: CropRatio {
    guard let (w, h) = parts, w != h else { return self }
    return Self.allCases.first { $0.parts.map { $0 == (h, w) } ?? false } ?? self
  }
}

/// Crop, rotate and mirror of one photo while it is edited. The crop is kept on the unturned photo, as the
/// server takes it, so turning never changes what is kept.
public struct TransformDraft: Hashable, Sendable {
  /// The photo's size after its EXIF orientation.
  public let size: PixelSize
  public var crop: UnitRect
  public var turn: Turn
  public var ratio: CropRatio
  /// Smallest side of a crop, so a handle can always be caught again.
  public static let smallest = 0.05

  public init(size: PixelSize, edits: [AssetEdit] = []) {
    self.size = size
    turn = Turn(edits)
    ratio = .free
    crop = .whole
    for case let .crop(r) in edits where !size.isEmpty {
      let w = Double(size.width), h = Double(size.height)
      crop = UnitRect(x: Double(r.x) / w, y: Double(r.y) / h, width: Double(r.width) / w, height: Double(r.height) / h)
    }
  }

  /// Nothing would be changed on the photo.
  public var isNeutral: Bool { turn == .none && cropPixels == nil }

  /// The crop as it is seen, on the turned photo.
  public var shownCrop: UnitRect {
    get { turn.apply(crop) }
    set { crop = turn.undo(newValue) }
  }

  /// Width over height of the turned photo, in pixels.
  public var shownAspect: Double {
    guard !size.isEmpty else { return 1 }
    let a = Double(size.width) / Double(size.height)
    return turn.isSideways ? 1 / a : a
  }

  /// Width over height the crop must keep, as seen; nil when free.
  public var lockedAspect: Double? {
    switch ratio {
    case .free: nil
    case .original: shownAspect
    default: ratio.parts.map { Double($0.0) / Double($0.1) }
    }
  }

  // MARK: Changes

  public mutating func rotate(clockwise: Bool) {
    turn = turn.rotated(quarterTurns: clockwise ? 1 : 3)
    ratio = ratio.flipped
  }

  public mutating func flip(_ axis: MirrorAxis) { turn = turn.flipped(axis) }

  /// The largest crop of that shape that fits, around the middle of the one there was (Flutter keeps the longest side).
  public mutating func choose(_ ratio: CropRatio) {
    self.ratio = ratio
    guard let aspect = lockedAspect else { return }
    let shown = shownCrop
    // In units of the turned photo's sides: a unit of width is `shownAspect` units of height.
    var w = 1.0, h = shownAspect / aspect
    if h > 1 {
      h = 1
      w = aspect / shownAspect
    }
    let x = min(max(shown.midX - w / 2, 0), 1 - w), y = min(max(shown.midY - h / 2, 0), 1 - h)
    shownCrop = UnitRect(x: x, y: y, width: w, height: h)
  }

  public mutating func reset() {
    crop = .whole
    turn = .none
    ratio = .free
  }

  /// Moved by a finger, as seen; it stays on the photo.
  public mutating func move(by dx: Double, _ dy: Double) {
    var r = shownCrop
    r.x = min(max(r.x + dx, 0), 1 - r.width)
    r.y = min(max(r.y + dy, 0), 1 - r.height)
    shownCrop = r
  }

  /// A box drawn by a finger from one place to another, as seen, at least `least` wide and high. It has no shape to keep.
  public mutating func draw(from a: (x: Double, y: Double), to b: (x: Double, y: Double), least: (width: Double, height: Double)) {
    func side(_ from: Double, _ to: Double, _ least: Double) -> (start: Double, size: Double) {
      let from = min(max(from, 0), 1), to = min(max(to, 0), 1)
      let size = min(max(abs(to - from), least, Self.smallest), 1)
      return (min(max(to < from ? from - size : from, 0), 1 - size), size)
    }
    let across = side(a.x, b.x, least.width), down = side(a.y, b.y, least.height)
    ratio = .free
    shownCrop = UnitRect(x: across.start, y: down.start, width: across.size, height: down.size)
  }

  /// Which sides a handle moves: -1 the left or top, 1 the right or bottom, 0 neither.
  public struct Handle: Hashable, Sendable {
    public let x: Int
    public let y: Int
    public init(x: Int, y: Int) {
      self.x = x
      self.y = y
    }

    public static let corners = [Handle(x: -1, y: -1), Handle(x: 1, y: -1), Handle(x: -1, y: 1), Handle(x: 1, y: 1)]
    public static let edges = [Handle(x: 0, y: -1), Handle(x: 0, y: 1), Handle(x: -1, y: 0), Handle(x: 1, y: 0)]
    public var isCorner: Bool { x != 0 && y != 0 }
  }

  /// A handle dragged, as seen. With a locked shape only corners resize, keeping the shape and the opposite corner.
  public mutating func drag(_ handle: Handle, by dx: Double, _ dy: Double) {
    var r = shownCrop
    let s = Self.smallest
    var left = r.x, top = r.y, right = r.x + r.width, bottom = r.y + r.height
    if handle.x < 0 { left = min(max(left + dx, 0), right - s) }
    if handle.x > 0 { right = max(min(right + dx, 1), left + s) }
    if handle.y < 0 { top = min(max(top + dy, 0), bottom - s) }
    if handle.y > 0 { bottom = max(min(bottom + dy, 1), top + s) }
    if let aspect = lockedAspect {
      guard handle.isCorner else { return }
      // Unit height per unit width that keeps the shape, then the larger side wins, within the photo.
      let k = shownAspect / aspect
      var w = right - left, h = bottom - top
      if h < w * k { h = w * k } else { w = h / k }
      let roomW = handle.x < 0 ? r.x + r.width : 1 - r.x
      let roomH = handle.y < 0 ? r.y + r.height : 1 - r.y
      let fit = min(1, roomW / w, roomH / h)
      w *= fit
      h *= fit
      if w < s || h < s { return }
      left = handle.x < 0 ? r.x + r.width - w : r.x
      top = handle.y < 0 ? r.y + r.height - h : r.y
      right = left + w
      bottom = top + h
    }
    r = UnitRect(x: left, y: top, width: right - left, height: bottom - top)
    shownCrop = r
  }

  // MARK: What is sent

  /// The crop in pixels, or nil when it keeps the whole photo. Never past the edge, which the server refuses.
  public var cropPixels: PixelRect? {
    guard !size.isEmpty else { return nil }
    let w = size.width, h = size.height
    let x = min(max(Int((crop.x * Double(w)).rounded()), 0), w - 1)
    let y = min(max(Int((crop.y * Double(h)).rounded()), 0), h - 1)
    let width = min(max(Int((crop.width * Double(w)).rounded()), 1), w - x)
    let height = min(max(Int((crop.height * Double(h)).rounded()), 1), h - y)
    if x == 0, y == 0, width == w, height == h { return nil }
    return PixelRect(x: x, y: y, width: width, height: height)
  }

  /// The crop first, as the server requires, then the mirror and the rotation. Empty is no edit at all.
  public var edits: [AssetEdit] { (cropPixels.map { [AssetEdit.crop($0)] } ?? []) + turn.edits }

  /// Whether the server would end up with the same photo as `other`.
  public func isSame(as other: TransformDraft) -> Bool { edits == other.edits }
}

/// A selection's quick rotation (web's `RotateAction`): the turn the photo already has, turned further. The crop is kept,
/// because it is counted on the unturned photo. Empty means none is left, which is sent as a removal.
public func rotatedEdits(_ edits: [AssetEdit], quarterTurns: Int) -> [AssetEdit] {
  let crop = edits.compactMap { if case let .crop(r) = $0 { AssetEdit.crop(r) } else { nil } }
  return crop + Turn(edits).rotated(quarterTurns: quarterTurns).edits
}
