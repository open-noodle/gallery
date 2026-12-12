/// Gallery's colour adjustment of a photo (`asset_image_adjust`, `GET/PUT/DELETE /assets/{id}/adjust`). Not one of Immich's
/// edits, because every installed app fails its sync on an action it cannot decode (`2026-09-20-image-adjust-tool-design.md`).
public struct ImageAdjust: Hashable, Sendable {
  /// -100 to 100, 0 is unchanged.
  public var exposure: Double
  public var contrast: Double
  public var saturation: Double
  /// For scanned film negatives.
  public var invert: Bool

  public init(exposure: Double = 0, contrast: Double = 0, saturation: Double = 0, invert: Bool = false) {
    self.exposure = Self.clamp(exposure)
    self.contrast = Self.clamp(contrast)
    self.saturation = Self.clamp(saturation)
    self.invert = invert
  }

  public static let neutral = ImageAdjust()
  public var isNeutral: Bool { self == .neutral }
  public static let range = -100.0...100.0

  static func clamp(_ v: Double) -> Double { v.isFinite ? min(max(v, -100), 100) : 0 }

  /// The CSS `saturate()` matrix the server and the web use (Filter Effects 1).
  public var saturationMatrix: [[Double]] {
    let s = 1 + saturation / 100
    return [
      [0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s],
      [0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s],
      [0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s],
    ]
  }

  public var brightness: Double { 1 + exposure / 100 }
  public var contrastFactor: Double { 1 + contrast / 100 }

  /// One colour, 0 to 1 per channel, as the server renders it (`server/src/gallery/utils/image-adjust.ts`): saturation,
  /// then invert, exposure and contrast, each clamped before the next. Kept in step with it; `ImageAdjustTests` holds the
  /// server's own cases.
  public func render(_ r: Double, _ g: Double, _ b: Double) -> (Double, Double, Double) {
    func clamp01(_ v: Double) -> Double { min(max(v, 0), 1) }
    func tone(_ value: Double) -> Double {
      var v = invert ? 1 - value : value
      if brightness != 1 { v = clamp01(v * brightness) }
      if contrastFactor != 1 { v = clamp01((v - 0.5) * contrastFactor + 0.5) }
      return v
    }
    if saturation == 0 { return (tone(r), tone(g), tone(b)) }
    let m = saturationMatrix
    let sr = clamp01(m[0][0] * r + m[0][1] * g + m[0][2] * b)
    let sg = clamp01(m[1][0] * r + m[1][1] * g + m[1][2] * b)
    let sb = clamp01(m[2][0] * r + m[2][1] * g + m[2][2] * b)
    return (tone(sr), tone(sg), tone(sb))
  }

  /// 8-bit, rounded as the server rounds.
  public func render8(_ r: UInt8, _ g: UInt8, _ b: UInt8) -> (UInt8, UInt8, UInt8) {
    if isNeutral { return (r, g, b) }
    let (x, y, z) = render(Double(r) / 255, Double(g) / 255, Double(b) / 255)
    func byte(_ v: Double) -> UInt8 { UInt8((v * 255).rounded(.toNearestOrAwayFromZero)) }
    return (byte(x), byte(y), byte(z))
  }
}
