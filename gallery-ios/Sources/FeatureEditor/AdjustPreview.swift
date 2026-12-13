import CoreGraphics
import CoreImage
import CoreModel
import Foundation

/// The colour preview, drawn here as the server will render it (`server/src/gallery/utils/image-adjust.ts`): the CSS
/// `saturate()` matrix, then invert and exposure, then contrast, each clamped before the next. Without colour management,
/// because the server and the browser work on the encoded values, not on light. `AdjustPreviewTests` holds it to the server's
/// arithmetic within one level.
public final class AdjustPreview: @unchecked Sendable {
  // CIContext is safe to share between threads; the rest is never changed.
  private let context = CIContext(options: [
    .workingColorSpace: NSNull(), .outputColorSpace: NSNull(), .workingFormat: CIFormat.RGBAf, .cacheIntermediates: false,
  ])

  public init() {}

  public func image(_ source: CGImage, _ adjust: ImageAdjust) -> CGImage? {
    if adjust.isNeutral { return source }
    let out = Self.filtered(CIImage(cgImage: source, options: [.colorSpace: NSNull()]), adjust)
    return context.createCGImage(
      out, from: out.extent, format: .RGBA8, colorSpace: source.colorSpace ?? CGColorSpace(name: CGColorSpace.sRGB))
  }

  static func filtered(_ input: CIImage, _ a: ImageAdjust) -> CIImage {
    var image = input
    if a.saturation != 0 {
      let m = a.saturationMatrix
      image = matrix(image, rows: m, bias: 0)
    }
    // invert(v) then brightness: b(1 - v) or b v.
    let b = a.brightness
    if a.invert || b != 1 {
      let k = a.invert ? -b : b
      image = matrix(image, rows: [[k, 0, 0], [0, k, 0], [0, 0, k]], bias: a.invert ? b : 0)
    }
    let c = a.contrastFactor
    if c != 1 { image = matrix(image, rows: [[c, 0, 0], [0, c, 0], [0, 0, c]], bias: 0.5 - 0.5 * c) }
    return image
  }

  /// One step and its clamp, as a browser clamps between filter functions.
  private static func matrix(_ image: CIImage, rows m: [[Double]], bias: Double) -> CIImage {
    func v(_ r: [Double]) -> CIVector { CIVector(x: r[0], y: r[1], z: r[2], w: 0) }
    return image.applyingFilter("CIColorMatrix", parameters: [
      "inputRVector": v(m[0]), "inputGVector": v(m[1]), "inputBVector": v(m[2]),
      "inputAVector": CIVector(x: 0, y: 0, z: 0, w: 1), "inputBiasVector": CIVector(x: bias, y: bias, z: bias, w: 0),
    ]).applyingFilter("CIColorClamp", parameters: [
      "inputMinComponents": CIVector(x: 0, y: 0, z: 0, w: 0), "inputMaxComponents": CIVector(x: 1, y: 1, z: 1, w: 1),
    ])
  }
}
