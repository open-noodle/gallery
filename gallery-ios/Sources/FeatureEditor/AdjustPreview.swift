import CoreGraphics
import CoreModel
import Foundation
import UIEditing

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
    PhotoCanvas.colour(out, adjust, region)
    return out.makeImage()
  }

  func magnified(_ photo: CGImage, _ bends: [LensBend], _ loupes: [Loupe], degrees: Double) -> CGImage? {
    Task.isCancelled ? nil : MarkupDrawing.magnified(photo, bends, loupes, degrees: degrees)
  }

  public func depthPicture(_ source: CGImage, _ depth: DepthMap, straightened degrees: Double) -> CGImage? {
    Task.isCancelled ? nil : portrait.depthPicture(source, depth, degrees: degrees)
  }

  /// A straightened photo is turned before it is coloured, as on the server: the vignette stays with the crop.
  static func draw(_ source: CGImage, _ adjust: ImageAdjust, region: UnitRect = .whole) -> CGImage? {
    if adjust.hasNeutralColours, adjust.straighten == 0 { return source }
    guard let canvas = straightened(source, adjust.straighten) else { return nil }
    if !adjust.hasNeutralColours { PhotoCanvas.colour(canvas, adjust, region) }
    return canvas.makeImage()
  }

  /// The photo's pixels, turned by so many degrees.
  static func straightened(_ source: CGImage, _ degrees: Double) -> CGContext? {
    let width = source.width, height = source.height
    guard let canvas = PhotoCanvas.canvas(source, width, height), canvas.data != nil else { return nil }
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

  static func copy(_ canvas: CGContext) -> CGContext? {
    guard let from = canvas.data,
          let out = CGContext(
            data: nil, width: canvas.width, height: canvas.height, bitsPerComponent: 8, bytesPerRow: canvas.bytesPerRow,
            space: canvas.colorSpace ?? CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
    else { return nil }
    out.data?.copyMemory(from: from, byteCount: canvas.bytesPerRow * canvas.height)
    return out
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
    guard let canvas = PhotoCanvas.canvas(source, width, height), let data = canvas.data else { return nil }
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

  /// The tones it has in these colours.
  func tones(_ adjust: ImageAdjust) -> Tones {
    if adjust.hasNeutralColours { return Tones(rgba: rgba) }
    var pixels = rgba
    let painter = AdjustPainter(adjust, width: width, height: height)
    pixels.withUnsafeMutableBufferPointer { painter.paint($0.baseAddress!, bytesPerRow: width * 4, rows: 0..<height) }
    return Tones(rgba: pixels)
  }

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
