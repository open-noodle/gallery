import CoreGraphics
import CoreModel
import Foundation

/// The colour preview, drawn here as the server will render the photo (`AdjustPainter`). Without colour management, because
/// the server and the browser work on the encoded values, not on light.
///
/// An actor, so that one picture is drawn at a time: while a slider moves, the ones that came too late are not drawn at all.
public actor AdjustPreview {
  public init() {}

  /// Nil when nobody waits for it any more.
  public func image(_ source: CGImage, _ adjust: ImageAdjust, region: UnitRect = .whole) -> CGImage? {
    Task.isCancelled ? nil : Self.draw(source, adjust, region: region)
  }

  /// A straightened photo is turned before it is coloured, as on the server: the vignette stays with the crop.
  static func draw(_ source: CGImage, _ adjust: ImageAdjust, region: UnitRect = .whole) -> CGImage? {
    if adjust.isNeutral { return source }
    let width = source.width, height = source.height
    guard let canvas = canvas(source, width, height), let data = canvas.data else { return nil }
    if adjust.straighten != 0 {
      let zoom = Straighten.zoom(width: Double(width), height: Double(height), degrees: adjust.straighten)
      canvas.translateBy(x: Double(width) / 2, y: Double(height) / 2)
      // Its y goes up, so clockwise is negative.
      canvas.rotate(by: -adjust.straighten * .pi / 180)
      canvas.scaleBy(x: zoom, y: zoom)
      canvas.translateBy(x: -Double(width) / 2, y: -Double(height) / 2)
    }
    canvas.interpolationQuality = .high
    canvas.draw(source, in: CGRect(x: 0, y: 0, width: width, height: height))
    if !adjust.hasNeutralColours {
      let painter = AdjustPainter(adjust, width: width, height: height, region: region)
      let bytes = canvas.bytesPerRow, parts = min(ProcessInfo.processInfo.activeProcessorCount, 8)
      nonisolated(unsafe) let pixels = data.assumingMemoryBound(to: UInt8.self)
      DispatchQueue.concurrentPerform(iterations: parts) { part in
        painter.paint(pixels, bytesPerRow: bytes, rows: (part * height / parts)..<((part + 1) * height / parts))
      }
    }
    return canvas.makeImage()
  }

  /// Eight bits of red, green, blue and nothing, in the photo's own colour space.
  static func canvas(_ source: CGImage, _ width: Int, _ height: Int) -> CGContext? {
    let own = source.colorSpace.flatMap { $0.model == .rgb && $0.supportsOutput ? $0 : nil }
    return CGContext(
      data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: own ?? CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
  }
}

/// A small copy of a photo whose pixels are looked at.
struct PixelSample: Sendable {
  let rgba: [UInt8]
  let width: Int
  let height: Int
  private let picture: CGImage

  init?(_ source: CGImage, longest: Int) {
    let scale = min(Double(longest) / Double(max(source.width, source.height)), 1)
    width = max(Int((Double(source.width) * scale).rounded()), 1)
    height = max(Int((Double(source.height) * scale).rounded()), 1)
    guard let canvas = AdjustPreview.canvas(source, width, height), let data = canvas.data else { return nil }
    canvas.interpolationQuality = .high
    canvas.draw(source, in: CGRect(x: 0, y: 0, width: width, height: height))
    guard let picture = canvas.makeImage() else { return nil }
    self.picture = picture
    let bytes = data.assumingMemoryBound(to: UInt8.self)
    var out: [UInt8] = []
    out.reserveCapacity(width * height * 4)
    for y in 0..<height {
      for x in 0..<width {
        let p = bytes + y * canvas.bytesPerRow + x * 4
        out += [p[0], p[1], p[2], 255]
      }
    }
    rgba = out
  }

  func image(_ adjust: ImageAdjust) -> CGImage? { AdjustPreview.draw(picture, adjust) }
}
