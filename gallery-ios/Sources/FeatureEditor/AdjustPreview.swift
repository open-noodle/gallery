import CoreGraphics
import CoreModel
import Foundation

/// The colour preview, drawn here as the server will render the photo (`AdjustPainter`). Without colour management, because
/// the server and the browser work on the encoded values, not on light.
///
/// An actor, so that one picture is drawn at a time: while a slider moves, the ones that came too late are not drawn at all.
public actor AdjustPreview {
  private var portrait = PortraitDrawing()

  public init() {}

  /// Nil when nobody waits for it any more. A portrait shows once there is a depth map to draw it with.
  public func image(_ source: CGImage, _ adjust: ImageAdjust, region: UnitRect = .whole, depth: DepthMap? = nil) -> CGImage? {
    if Task.isCancelled { return nil }
    guard let depth, adjust.portrait.isActive else { return Self.draw(source, adjust, region: region) }
    guard let lit = portrait.canvas(source, depth, adjust.portrait, degrees: adjust.straighten), !Task.isCancelled else { return nil }
    if adjust.hasNeutralColours { return lit.makeImage() }
    guard let out = Self.copy(lit) else { return nil }
    Self.colour(out, adjust, region)
    return out.makeImage()
  }

  func magnified(_ photo: CGImage, _ loupes: [Loupe], degrees: Double) -> CGImage? {
    Task.isCancelled ? nil : MarkupDrawing.magnified(photo, loupes, degrees: degrees)
  }

  public func depthPicture(_ source: CGImage, _ depth: DepthMap, straightened degrees: Double) -> CGImage? {
    Task.isCancelled ? nil : portrait.depthPicture(source, depth, degrees: degrees)
  }

  /// A straightened photo is turned before it is coloured, as on the server: the vignette stays with the crop.
  static func draw(_ source: CGImage, _ adjust: ImageAdjust, region: UnitRect = .whole) -> CGImage? {
    if adjust.hasNeutralColours, adjust.straighten == 0 { return source }
    guard let canvas = straightened(source, adjust.straighten) else { return nil }
    if !adjust.hasNeutralColours { colour(canvas, adjust, region) }
    return canvas.makeImage()
  }

  /// The photo's pixels, turned by so many degrees.
  static func straightened(_ source: CGImage, _ degrees: Double) -> CGContext? {
    let width = source.width, height = source.height
    guard let canvas = canvas(source, width, height), canvas.data != nil else { return nil }
    if degrees != 0 {
      let zoom = Straighten.zoom(width: Double(width), height: Double(height), degrees: degrees)
      canvas.translateBy(x: Double(width) / 2, y: Double(height) / 2)
      // Its y goes up, so clockwise is negative.
      canvas.rotate(by: -degrees * .pi / 180)
      canvas.scaleBy(x: zoom, y: zoom)
      canvas.translateBy(x: -Double(width) / 2, y: -Double(height) / 2)
    }
    canvas.interpolationQuality = .high
    canvas.draw(source, in: CGRect(x: 0, y: 0, width: width, height: height))
    return canvas
  }

  private static func colour(_ canvas: CGContext, _ adjust: ImageAdjust, _ region: UnitRect) {
    let painter = AdjustPainter(adjust, width: canvas.width, height: canvas.height, region: region)
    paint(canvas) { painter.paint($0, bytesPerRow: $1, rows: $2) }
  }

  /// Rows of the picture painted on every core at once.
  static func paint(_ canvas: CGContext, _ body: @Sendable (UnsafeMutablePointer<UInt8>, Int, Range<Int>) -> Void) {
    guard let data = canvas.data else { return }
    let bytes = canvas.bytesPerRow, height = canvas.height, parts = min(ProcessInfo.processInfo.activeProcessorCount, 8)
    nonisolated(unsafe) let pixels = data.assumingMemoryBound(to: UInt8.self)
    DispatchQueue.concurrentPerform(iterations: parts) { part in
      body(pixels, bytes, (part * height / parts)..<((part + 1) * height / parts))
    }
  }

  static func copy(_ canvas: CGContext) -> CGContext? {
    guard let from = canvas.data,
          let out = CGContext(
            data: nil, width: canvas.width, height: canvas.height, bitsPerComponent: 8, bytesPerRow: canvas.bytesPerRow,
            space: canvas.colorSpace ?? CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
    else { return nil }
    out.data?.copyMemory(from: from, byteCount: canvas.bytesPerRow * canvas.height)
    return out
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
  let picture: CGImage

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

  /// The photo in each light, on what `portrait` is aimed at.
  func lights(_ depth: DepthMap, _ portrait: Portrait) -> [PortraitLight: CGImage] {
    var drawing = PortraitDrawing(), out: [PortraitLight: CGImage] = [.natural: picture]
    for light in PortraitLight.allCases where light != .natural && !Task.isCancelled {
      var p = portrait
      (p.blur, p.backdrop, p.light, p.lightStrength) = (0, 0, light, 100)
      out[light] = drawing.canvas(picture, depth, p, degrees: 0)?.makeImage()
    }
    return out
  }
}
