import CoreGraphics
import CoreModel
import Foundation
import UIEditing

extension DepthMap {
  /// The values as they are in the file: drawing the picture would change its greys on the way through a colour space.
  init?(_ picture: CGImage) {
    guard picture.bitsPerComponent == 8, let data = picture.dataProvider?.data else { return nil }
    let bytes = [UInt8](data as Data)
    let width = picture.width, height = picture.height, step = picture.bitsPerPixel / 8, row = picture.bytesPerRow
    // A grey picture has the same value in each colour; the second byte of four is one, whichever end alpha is at.
    let channel = step == 4 ? 1 : 0
    guard step > 0, bytes.count >= row * (height - 1) + width * step else { return nil }
    var values: [UInt8] = []
    values.reserveCapacity(width * height)
    for y in 0..<height {
      for x in 0..<width { values.append(bytes[y * row + x * step + channel]) }
    }
    self.init(values: values, width: width, height: height)
  }
}

/// A portrait being drawn at one size. What a change does not touch is kept: a colour draws no light again, a light no blur.
struct PortraitDrawing {
  private struct Turned {
    let source: CGImage
    let depth: DepthMap
    let degrees: Double
    let canvas: CGContext
    let work: PortraitWork
  }

  private var turned: Turned?
  private var blurs: (blur: Double, focus: Double, made: PortraitWork.Blurs)?
  private var lit: (portrait: Portrait, canvas: CGContext)?

  /// The photo with the portrait, in its own colours; to be copied, not painted on.
  mutating func canvas(_ source: CGImage, _ depth: DepthMap, _ portrait: Portrait, degrees: Double) -> CGContext? {
    guard let turned = turn(source, depth, degrees) else { return nil }
    if let lit, lit.portrait == portrait { return lit.canvas }
    if portrait.blur > 0, blurs?.blur != portrait.blur || blurs?.focus != portrait.focus {
      blurs = (portrait.blur, portrait.focus, turned.work.blurs(blur: portrait.blur, focus: portrait.focus))
    }
    guard !Task.isCancelled, let out = AdjustPreview.copy(turned.canvas) else { return nil }
    let painter = PortraitPainter(
      portrait, turned.work, blurs: portrait.blur > 0 ? blurs?.made : nil, width: source.width, height: source.height)
    PhotoCanvas.paint(out) { painter.paint($0, bytesPerRow: $1, rows: $2) }
    lit = (portrait, out)
    return out
  }

  /// How near things are, with the photo's own edges: what the blur goes by.
  mutating func depthPicture(_ source: CGImage, _ depth: DepthMap, degrees: Double) -> CGImage? {
    guard let work = turn(source, depth, degrees)?.work else { return nil }
    let greys = Data(work.near.map { UInt8($0 * 255 + 0.5) })
    guard let provider = CGDataProvider(data: greys as CFData) else { return nil }
    return CGImage(
      width: work.width, height: work.height, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: work.width,
      space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue), provider: provider,
      decode: nil, shouldInterpolate: true, intent: .defaultIntent)
  }

  private mutating func turn(_ source: CGImage, _ depth: DepthMap, _ degrees: Double) -> Turned? {
    if let turned, turned.source === source, turned.degrees == degrees, turned.depth == depth { return turned }
    guard let canvas = AdjustPreview.straightened(source, degrees), let data = canvas.data else { return nil }
    let work = PortraitWork(
      data.assumingMemoryBound(to: UInt8.self), bytesPerRow: canvas.bytesPerRow, width: source.width, height: source.height, depth: depth,
      degrees: degrees)
    let made = Turned(source: source, depth: depth, degrees: degrees, canvas: canvas, work: work)
    (turned, blurs, lit) = (made, nil, nil)
    return made
  }
}
