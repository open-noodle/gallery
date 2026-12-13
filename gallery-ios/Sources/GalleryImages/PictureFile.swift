import CoreGraphics
import Foundation
import ImageIO

/// The file of a picture, as it came. Decoded off the main thread at the size it is needed, within limits whatever the file
/// says of itself.
public struct PictureFile: Sendable {
  private enum Bytes: Sendable {
    case data(Data)
    case file(URL)
  }

  private let bytes: Bytes

  public init(_ data: Data) { bytes = .data(data) }
  public init(_ file: URL) { bytes = .file(file) }

  /// No picture is larger in memory: 96 MB. Enough for every pixel of a photo of 24 megapixels, and for five times a screen.
  public static let mostPixels = 24_000_000
  public static let mostSide = 16_000
  /// Files that say they are larger are not decoded at all. Baseline JPEG and HEIC are read in parts; a progressive JPEG and
  /// everything else are held in memory whole first.
  static let mostInParts = 250_000_000, mostWhole = 50_000_000
  static let mostFrames = 5_000

  public struct Info: Hashable, Sendable {
    /// As they are shown, turned as the file says.
    public let width: Int, height: Int
    public let frames: Int
    /// A file like this is decoded.
    public let isSafe: Bool
    public var ratio: Double { Double(width) / Double(max(height, 1)) }
  }

  private var source: CGImageSource? {
    let options = [kCGImageSourceShouldCache: false] as CFDictionary
    return switch bytes {
    case .data(let data): CGImageSourceCreateWithData(data as CFData, options)
    case .file(let url): CGImageSourceCreateWithURL(url as CFURL, options)
    }
  }

  public var info: Info? { source.flatMap(Self.info) }

  private static func info(_ s: CGImageSource) -> Info? {
    guard let p = CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as? [CFString: Any],
      let w = p[kCGImagePropertyPixelWidth] as? Int,
      let h = p[kCGImagePropertyPixelHeight] as? Int, w > 0, h > 0
    else { return nil }
    let turned = (p[kCGImagePropertyOrientation] as? Int ?? 1) > 4
    let type = (CGImageSourceGetType(s) as String?) ?? ""
    let jfif = p[kCGImagePropertyJFIFDictionary] as? [CFString: Any]
    let progressive = (jfif?[kCGImagePropertyJFIFIsProgressive] as? Bool) ?? false
    let inParts = (type == "public.jpeg" && !progressive) || type == "public.heic" || type == "public.heif"
    let count = CGImageSourceGetCount(s)
    let frames = count > 1 && isSequence(type) ? count : 1
    return Info(
      width: turned ? h : w, height: turned ? w : h, frames: frames, isSafe: isSafe(w, h, inParts: inParts, frames: frames))
  }

  static func isSafe(_ w: Int, _ h: Int, inParts: Bool, frames: Int) -> Bool {
    let (pixels, over) = w.multipliedReportingOverflow(by: h)
    return !over && pixels <= (inParts ? mostInParts : mostWhole) && frames <= mostFrames
  }

  /// Several pictures in one of these are one that moves; in others they are pages, or sizes.
  private static func isSequence(_ type: String) -> Bool {
    ["com.compuserve.gif", "public.png", "org.webmproject.webp", "public.heics", "public.avis"].contains(type)
  }

  /// At most `long` pixels on its longer side, within the limits, and no larger than it is. `hdr` keeps what is brighter than
  /// white, for who can show it.
  public func decode(long: Int, hdr: Bool = false) -> CGImage? {
    guard let s = source, let info = Self.info(s), info.isSafe else { return nil }
    return Self.image(s, 0, Self.limited(long, info), hdr)
  }

  static func limited(_ long: Int, _ info: Info) -> Int {
    let w = Double(info.width), h = Double(info.height)
    let most = max(w, h) * min(1, (Double(mostPixels) / (w * h)).squareRoot())
    return max(1, min(min(long, mostSide), Int(most)))
  }

  private static func image(_ s: CGImageSource, _ at: Int, _ long: Int, _ hdr: Bool) -> CGImage? {
    var options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: long,
      kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true
    ]
    if hdr { options[kCGImageSourceDecodeRequest] = kCGImageSourceDecodeToHDR }
    return CGImageSourceCreateThumbnailAtIndex(s, at, options as CFDictionary)
  }

  /// A picture that moves, its frames decoded one at a time as they are due. Nil for one that does not.
  public func animation(long: Int) -> PictureAnimation? {
    guard let s = source, let info = Self.info(s), info.isSafe, info.frames > 1 else { return nil }
    return PictureAnimation(s, frames: info.frames, long: Self.limited(long, info))
  }

  /// Pixels on the longer side of a picture that fits into a box of so many.
  public static func long(_ ratio: Double, in box: CGSize) -> Int {
    guard ratio > 0, ratio.isFinite, box.width > 0, box.height > 0 else { return Int(max(box.width, box.height, 1)) }
    let w = min(box.width, box.height * ratio)
    return Int(max(w, w / ratio).rounded(.up))
  }
}

/// Its frames belong to one reader at a time, in order.
public final class PictureAnimation: @unchecked Sendable {
  private let source: CGImageSource
  private let long: Int
  public let frames: Int
  /// Nil for ever.
  public let loops: Int?
  private let lock = NSLock()

  init(_ source: CGImageSource, frames: Int, long: Int) {
    self.source = source
    self.frames = frames
    self.long = long
    let all = CGImageSourceCopyProperties(source, nil) as? [CFString: Any] ?? [:]
    let times = Self.families.compactMap { (all[$0.0] as? [CFString: Any])?[$0.1] as? Int }.first
    loops = times.flatMap { $0 > 0 ? $0 : nil }
  }

  private static var families: [(CFString, CFString, CFString, CFString)] {
    [
      (
        kCGImagePropertyGIFDictionary, kCGImagePropertyGIFLoopCount, kCGImagePropertyGIFUnclampedDelayTime,
        kCGImagePropertyGIFDelayTime
      ),
      (
        kCGImagePropertyPNGDictionary, kCGImagePropertyAPNGLoopCount, kCGImagePropertyAPNGUnclampedDelayTime,
        kCGImagePropertyAPNGDelayTime
      ),
      (
        kCGImagePropertyWebPDictionary, kCGImagePropertyWebPLoopCount, kCGImagePropertyWebPUnclampedDelayTime,
        kCGImagePropertyWebPDelayTime
      ),
      (
        kCGImagePropertyHEICSDictionary, kCGImagePropertyHEICSLoopCount, kCGImagePropertyHEICSUnclampedDelayTime,
        kCGImagePropertyHEICSDelayTime
      )
    ]
  }

  /// Seconds. What says it is faster than browsers go is shown as slowly as they show it.
  public func delay(_ frame: Int) -> Double {
    lock.lock()
    defer { lock.unlock() }
    let p = CGImageSourceCopyPropertiesAtIndex(source, frame, nil) as? [CFString: Any] ?? [:]
    for (family, _, unclamped, clamped) in Self.families {
      guard let d = p[family] as? [CFString: Any], let s = d[unclamped] as? Double ?? d[clamped] as? Double else { continue }
      return s < 0.011 ? 0.1 : s
    }
    return 0.1
  }

  public func image(_ frame: Int) -> CGImage? {
    lock.lock()
    defer { lock.unlock() }
    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: long,
      kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true
    ]
    return CGImageSourceCreateThumbnailAtIndex(source, frame, options as CFDictionary)
  }
}
