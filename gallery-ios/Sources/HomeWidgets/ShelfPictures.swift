import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// The pictures of the shelf: written by the app from what it already decoded, read by the extension at the widget's size.
public enum ShelfPictures {
  /// A JPEG whose shorter side is `bounds.side` at most and whose longer is `bounds.longest` at most, without its metadata (no
  /// place, no camera). Nil when it does not fit `bounds.bytesPerPicture` even at a lower quality.
  public static func encode(_ image: CGImage, _ bounds: ShelfBounds = .standard) -> Data? {
    let short = min(image.width, image.height), long = max(image.width, image.height)
    guard short > 0 else { return nil }
    let scale = min(1, Double(bounds.side) / Double(short), Double(bounds.longest) / Double(long))
    let width = max(1, Int((Double(image.width) * scale).rounded())), height = max(1, Int((Double(image.height) * scale).rounded()))
    guard let space = CGColorSpace(name: CGColorSpace.sRGB),
          let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
          ) else { return nil }
    context.interpolationQuality = .high
    context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
    guard let scaled = context.makeImage() else { return nil }
    for quality in [0.8, 0.6, 0.4] {
      let out = NSMutableData()
      guard let target = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
      CGImageDestinationAddImage(target, scaled, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
      guard CGImageDestinationFinalize(target) else { return nil }
      if out.length <= bounds.bytesPerPicture { return out as Data }
    }
    return nil
  }

  /// The longer side to decode a picture of `width` by `height` at, to fill `target` pixels: never more than twice the widget's
  /// longer side (Flutter's cap, 35.3), since a panorama filling a widget would otherwise outgrow its memory.
  public static func decodeSide(width: Int, height: Int, target: CGSize) -> Int {
    guard width > 0, height > 0, target.width > 0, target.height > 0 else { return 1 }
    let scale = max(target.width / CGFloat(width), target.height / CGFloat(height))
    // Up, but not for what floating point adds to a whole number.
    let fill = Int((CGFloat(max(width, height)) * scale - 0.001).rounded(.up))
    let cap = Int(max(target.width, target.height)) * 2
    return max(1, min(fill, cap))
  }

  /// The middle of the picture at `url` with the widget's shape, `target` pixels or fewer. Nil for what is not a picture the app
  /// wrote: too many bytes or pixels for one.
  public static func decode(_ url: URL, target: CGSize, bounds: ShelfBounds = .standard) -> CGImage? {
    let size = ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.intValue ?? .max
    guard size <= bounds.bytesPerPicture, let source = CGImageSourceCreateWithURL(url as CFURL, nil),
          let facts = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = facts[kCGImagePropertyPixelWidth] as? Int, let height = facts[kCGImagePropertyPixelHeight] as? Int,
          max(width, height) <= bounds.longest, min(width, height) <= bounds.side
    else { return nil }
    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
      kCGImageSourceThumbnailMaxPixelSize: decodeSide(width: width, height: height, target: target),
      kCGImageSourceShouldCacheImmediately: true,
    ]
    guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
    return crop(image, to: target)
  }

  /// The middle, in the shape of `target`.
  static func crop(_ image: CGImage, to target: CGSize) -> CGImage {
    guard target.width > 0, target.height > 0 else { return image }
    let ratio = target.width / target.height
    let full = CGSize(width: image.width, height: image.height)
    let width = min(full.width, full.height * ratio).rounded(), height = min(full.height, full.width / ratio).rounded()
    let rect = CGRect(x: ((full.width - width) / 2).rounded(), y: ((full.height - height) / 2).rounded(), width: width, height: height)
    return image.cropping(to: rect) ?? image
  }
}
