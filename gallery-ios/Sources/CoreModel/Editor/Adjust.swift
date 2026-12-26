import Foundation

/// Gallery's colour adjustment and straightening of a photo (`asset_image_adjust`, `GET/PUT/DELETE /assets/{id}/adjust`). Not
/// one of Immich's edits, because every installed app fails its sync on an action it cannot decode
/// (`2026-09-20-image-adjust-tool-design.md`).
public struct ImageAdjust: Hashable, Sendable {
  /// One slider, in the order the server draws them and with its name there.
  public enum Amount: String, CaseIterable, Hashable, Sendable {
    case exposure, contrast, saturation, highlights, shadows, warmth, tint, vibrance, fade, vignette

    public var range: ClosedRange<Double> { self == .fade ? 0...100 : -100...100 }
    /// Known to every server that adjusts; the others only to one that answers with them.
    public var isFirst: Bool { self == .exposure || self == .contrast || self == .saturation }
  }

  private var amounts = [Double](repeating: 0, count: Amount.allCases.count)
  /// For scanned film negatives.
  public var invert = false
  /// Degrees clockwise, -45 to 45.
  public var straighten = 0.0 { didSet { straighten = Self.clamp(straighten, Self.straightenRange) } }
  /// Blur and light by how near things are. One that changes nothing is none, wherever it was aimed.
  public var portrait = Portrait.none { didSet { if !portrait.isActive { portrait = .none } } }

  public init(_ amounts: [Amount: Double], invert: Bool = false, straighten: Double = 0) {
    self.invert = invert
    self.straighten = Self.clamp(straighten, Self.straightenRange)
    for (amount, value) in amounts { self[amount] = value }
  }

  public init(exposure: Double = 0, contrast: Double = 0, saturation: Double = 0, invert: Bool = false, straighten: Double = 0) {
    self.init([.exposure: exposure, .contrast: contrast, .saturation: saturation], invert: invert, straighten: straighten)
  }

  public subscript(_ amount: Amount) -> Double {
    get { amounts[Self.place(amount)] }
    set { amounts[Self.place(amount)] = Self.clamp(newValue, amount.range) }
  }

  public var exposure: Double {
    get { self[.exposure] }
    set { self[.exposure] = newValue }
  }
  public var contrast: Double {
    get { self[.contrast] }
    set { self[.contrast] = newValue }
  }
  public var saturation: Double {
    get { self[.saturation] }
    set { self[.saturation] = newValue }
  }

  public static let neutral = ImageAdjust()
  public static let straightenRange = -45.0...45.0
  public var isNeutral: Bool { self == .neutral }
  /// The photo keeps its own colours, straightened or a portrait or not.
  public var hasNeutralColours: Bool { !invert && amounts.allSatisfy { $0 == 0 } }

  /// These colours on a photo that stays as straight and the portrait it is.
  public func colours(of other: ImageAdjust) -> ImageAdjust {
    var out = other
    out.straighten = straighten
    out.portrait = portrait
    return out
  }

  private static func place(_ amount: Amount) -> Int { Amount.allCases.firstIndex(of: amount)! }

  static func clamp(_ v: Double, _ range: ClosedRange<Double>) -> Double {
    v.isFinite ? min(max(v, range.lowerBound), range.upperBound) : 0
  }
}

/// What a server's answer says it can do. An older one leaves the newer values out: their controls are hidden then.
public struct AdjustSupport: Hashable, Sendable {
  /// Highlights, shadows, warmth, tint, vibrance, fade and vignette, and with them looks and Auto.
  public var looks: Bool
  public var straighten: Bool
  /// Blur and light by depth.
  public var portrait: Bool
  /// It also holds values this app does not know, which only a removal takes away.
  public var hasMore: Bool

  public init(looks: Bool = false, straighten: Bool = false, portrait: Bool = false, hasMore: Bool = false) {
    self.looks = looks
    self.straighten = straighten
    self.portrait = portrait
    self.hasMore = hasMore
  }
}

public struct AdjustRead: Hashable, Sendable {
  public var adjust: ImageAdjust
  public var support: AdjustSupport

  public init(_ adjust: ImageAdjust = .neutral, support: AdjustSupport = AdjustSupport()) {
    self.adjust = adjust
    self.support = support
  }
}

/// Math.round of the web: halves up, never minus zero.
func webRound(_ v: Double) -> Double { (v + 0.5).rounded(.down) + 0 }

/// Draws an adjustment's colours into RGBA pixels: `adjustPixels` of `web/src/lib/gallery/edit/image-adjust.ts`, which is the
/// arithmetic the server renders the saved photo with (`native/crates/native_core/src/gallery.rs`). The shared fixture
/// `editor/editor.json` holds all of them to the same pictures.
public struct AdjustPainter: Sendable {
  private static let steps = 4096
  private let red: [Double], green: [Double], blue: [Double]
  private let mixes: Bool
  private let saturation: Double, vibrance: Double, vignette: Double
  private let across: [Double], down: [Double]

  /// The vignette sits in `region`: the crop, while the preview shows the whole photo.
  public init(_ adjust: ImageAdjust, width: Int, height: Int, region: UnitRect = .whole) {
    let warmth = adjust[.warmth] / 100, tint = adjust[.tint] / 100
    func table(_ gain: Double) -> [Double] {
      let tone = Self.tone(adjust, gain)
      // 4080 is 16 steps for each of the 255 codes, so an unmixed colour is looked up exactly.
      return (0..<Self.steps).map { tone(min(Double($0) / 4080, 1)) }
    }
    red = table((1 + 0.2 * warmth) * (1 + 0.075 * tint))
    green = table(1 - 0.15 * tint)
    blue = table((1 - 0.2 * warmth) * (1 + 0.075 * tint))
    mixes = adjust[.saturation] != 0 || adjust[.vibrance] != 0
    saturation = 1 + adjust[.saturation] / 100
    vibrance = adjust[.vibrance] / 100
    vignette = adjust[.vignette] / 100 * 0.8
    func reach(_ count: Int, _ start: Double, _ size: Double) -> [Double] {
      (0..<count).map {
        let offset = Self.clamp(((Double($0) + 0.5) / Double(count) - start) / size) * 2 - 1
        return offset * offset / 2
      }
    }
    across = reach(width, region.x, region.width)
    down = reach(height, region.y, region.height)
  }

  @inline(__always) private static func clamp(_ v: Double) -> Double { min(max(v, 0), 1) }

  private static func tone(_ adjust: ImageAdjust, _ gain: Double) -> (Double) -> Double {
    let brightness = 1 + adjust[.exposure] / 100, contrast = 1 + adjust[.contrast] / 100
    let shadows = adjust[.shadows] / 100 * (adjust[.shadows] > 0 ? 0.2 : 0.1)
    let highlights = adjust[.highlights] / 100 * (adjust[.highlights] < 0 ? 0.2 : 0.1)
    let fade = adjust[.fade] / 100, peak = 27.0 / 256
    return { input in
      var v = adjust.invert ? 1 - input : input
      v = clamp(v * brightness)
      v = clamp((v - 0.5) * contrast + 0.5)
      v = clamp(v * gain)
      let rest = 1 - v
      v += (shadows * v * rest * rest * rest + highlights * v * v * v * rest) / peak
      return clamp(v * (1 - 0.25 * fade) + 0.12 * fade)
    }
  }

  /// Some rows of a picture as wide and high as this was made for. Alpha stays. Rows do not share anything, so parts of a
  /// picture may be drawn at the same time.
  public func paint(_ pixels: UnsafeMutablePointer<UInt8>, bytesPerRow: Int, rows: Range<Int>) {
    red.withUnsafeBufferPointer { red in
      green.withUnsafeBufferPointer { green in
        blue.withUnsafeBufferPointer { blue in
          across.withUnsafeBufferPointer { across in
            for y in rows { row(pixels + y * bytesPerRow, down[y], red, green, blue, across) }
          }
        }
      }
    }
  }

  @inline(__always) private func row(
    _ line: UnsafeMutablePointer<UInt8>, _ down: Double, _ red: UnsafeBufferPointer<Double>, _ green: UnsafeBufferPointer<Double>,
    _ blue: UnsafeBufferPointer<Double>, _ across: UnsafeBufferPointer<Double>
  ) {
    var p = line
    for x in 0..<across.count {
      var r = Double(p[0]) / 255, g = Double(p[1]) / 255, b = Double(p[2]) / 255
      if mixes {
        let luma = 0.213 * r + 0.715 * g + 0.072 * b
        r = Self.clamp(luma + (r - luma) * saturation)
        g = Self.clamp(luma + (g - luma) * saturation)
        b = Self.clamp(luma + (b - luma) * saturation)
        if vibrance != 0 {
          let amount = 1 + vibrance * (1 - (max(r, g, b) - min(r, g, b)))
          let middle = 0.213 * r + 0.715 * g + 0.072 * b
          r = Self.clamp(middle + (r - middle) * amount)
          g = Self.clamp(middle + (g - middle) * amount)
          b = Self.clamp(middle + (b - middle) * amount)
        }
      }
      r = red[Int(r * 4080 + 0.5)]
      g = green[Int(g * 4080 + 0.5)]
      b = blue[Int(b * 4080 + 0.5)]
      if vignette != 0 {
        let distance = down + across[x]
        let amount = vignette * distance * distance
        if amount > 0 {
          r *= 1 - amount
          g *= 1 - amount
          b *= 1 - amount
        } else {
          r -= (1 - r) * amount
          g -= (1 - g) * amount
          b -= (1 - b) * amount
        }
      }
      p[0] = UInt8(r * 255 + 0.5)
      p[1] = UInt8(g * 255 + 0.5)
      p[2] = UInt8(b * 255 + 0.5)
      p += 4
    }
  }
}
