import CoreGraphics
import Foundation
import ImageIO

/// Pictures in the pixel format the compositor wants: BGRA, rows on 64 bytes.
public enum Bitmap {
  public static let space = CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB()

  public static func context(_ w: Int, _ h: Int) -> CGContext? {
    CGContext(
      data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: (w * 4 + 63) / 64 * 64, space: space,
      bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
    )
  }

  /// 0xAARRGGBB pixels.
  public static func image(_ px: inout [UInt32], _ w: Int, _ h: Int, alpha: Bool) -> CGImage? {
    let info = (alpha ? CGImageAlphaInfo.premultipliedFirst : .noneSkipFirst).rawValue | CGBitmapInfo.byteOrder32Little.rawValue
    return px.withUnsafeMutableBytes {
      CGContext(
        data: $0.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
        space: alpha ? space : CGColorSpaceCreateDeviceRGB(), bitmapInfo: info
      )?.makeImage()
    }
  }

  /// A file decoded so that its shorter side is what is asked for, or its own. Off the main thread.
  public static func decode(_ url: URL, short: CGFloat) -> CGImage? {
    guard let s = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
      let p = CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as? [CFString: Any],
      let w = p[kCGImagePropertyPixelWidth] as? CGFloat, let h = p[kCGImagePropertyPixelHeight] as? CGFloat, min(w, h) > 0
    else { return nil }
    let long = min(max(w, h), max(w, h) * short / min(w, h))
    return CGImageSourceCreateThumbnailAtIndex(
      s, 0,
      [
        kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: Int(long.rounded(.up)),
        kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true
      ] as CFDictionary)
  }

  /// Center square, at most as large as the picture has pixels for.
  public static func square(_ img: CGImage, _ side: Int) -> CGImage? {
    let s = min(side, min(img.width, img.height))
    guard s > 0, let c = context(s, s) else { return nil }
    c.interpolationQuality = .medium
    let k = CGFloat(s) / CGFloat(min(img.width, img.height))
    let w = CGFloat(img.width) * k, h = CGFloat(img.height) * k
    c.draw(img, in: CGRect(x: (CGFloat(s) - w) / 2, y: (CGFloat(s) - h) / 2, width: w, height: h))
    return c.makeImage()
  }
}
