import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import UIEditing

/// The edited photo at full size, for one that is edited on this device: drawn as the server draws it (straightened, coloured,
/// cropped, then mirrored and turned), and written with what its file says of when, where and how it was taken.
///
/// What is brighter than white (a gain map) is not kept, as it is not on the server.
enum DeviceCopy {
  /// Drawn no larger: two of these are in memory at once, 400 MB. Every pixel of a 48 megapixel photo.
  static let mostPixels = 50_000_000
  /// Not even opened.
  static let mostInFile = 250_000_000
  static let quality = 0.92

  /// As it is shown, turned as the file says.
  static func size(_ data: Data) -> PixelSize? { source(data).flatMap(size) }

  static func picture(_ data: Data, longest: Int) -> CGImage? {
    guard let source = source(data), let size = size(source) else { return nil }
    return image(source, min(longest, max(size.width, size.height)))
  }

  /// Nil when it cannot be drawn. `taken` is for a file that has no date of its own.
  static func jpeg(_ data: Data, _ adjust: ImageAdjust, _ transform: TransformDraft, _ marks: [MarkupMark] = [], taken: Date, zone: TimeZone = .current) -> Data? {
    guard let source = source(data), let size = size(source) else { return nil }
    let fits = min(1, (Double(mostPixels) / (Double(size.width) * Double(size.height))).squareRoot())
    let longest = Int(Double(max(size.width, size.height)) * fits)
    guard let made = autoreleasepool(invoking: { image(source, longest).flatMap { draw($0, adjust, transform, marks) } }) else { return nil }
    let out = NSMutableData()
    guard let file = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil) else { return nil }
    CGImageDestinationAddImage(file, made, facts(source, made, taken, zone) as CFDictionary)
    return CGImageDestinationFinalize(file) ? out as Data : nil
  }

  static func draw(_ photo: CGImage, _ adjust: ImageAdjust, _ transform: TransformDraft, _ marks: [MarkupMark] = []) -> CGImage? {
    guard var coloured = AdjustPreview.draw(photo, adjust, region: transform.crop) else { return nil }
    if !marks.isEmpty {
      guard let marked = MarkupDrawing.lay(marks, on: coloured, degrees: adjust.straighten, turn: transform.turn) else { return nil }
      coloured = marked
    }
    // The same part of the photo, also where it was too large to be read whole.
    var here = TransformDraft(size: PixelSize(width: photo.width, height: photo.height))
    here.crop = transform.crop
    guard let cut = here.cropPixels else { return turned(coloured, transform.turn) }
    return coloured.cropping(to: CGRect(x: cut.x, y: cut.y, width: cut.width, height: cut.height)).flatMap { turned($0, transform.turn) }
  }

  /// Mirrored first, then turned clockwise.
  private static func turned(_ photo: CGImage, _ turn: Turn) -> CGImage? {
    if turn == .none { return photo }
    let w = Double(photo.width), h = Double(photo.height)
    guard let canvas = PhotoCanvas.canvas(photo, turn.isSideways ? photo.height : photo.width, turn.isSideways ? photo.width : photo.height)
    else { return nil }
    canvas.translateBy(x: Double(canvas.width) / 2, y: Double(canvas.height) / 2)
    // Its y goes up, so clockwise is negative.
    canvas.rotate(by: -Double(turn.quarterTurns) * .pi / 2)
    if turn.mirrored { canvas.scaleBy(x: -1, y: 1) }
    canvas.interpolationQuality = .none
    canvas.draw(photo, in: CGRect(x: -w / 2, y: -h / 2, width: w, height: h))
    return canvas.makeImage()
  }

  // MARK: Files

  private static func source(_ data: Data) -> CGImageSource? {
    CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary)
  }

  private static func properties(_ source: CGImageSource) -> [CFString: Any] {
    CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] ?? [:]
  }

  private static func size(_ source: CGImageSource) -> PixelSize? {
    let p = properties(source)
    guard let w = p[kCGImagePropertyPixelWidth] as? Int, let h = p[kCGImagePropertyPixelHeight] as? Int, w > 0, h > 0 else { return nil }
    let (pixels, over) = w.multipliedReportingOverflow(by: h)
    guard !over, pixels <= mostInFile else { return nil }
    let sideways = (p[kCGImagePropertyOrientation] as? Int ?? 1) > 4
    return PixelSize(width: sideways ? h : w, height: sideways ? w : h)
  }

  private static func image(_ source: CGImageSource, _ longest: Int) -> CGImage? {
    CGImageSourceCreateThumbnailAtIndex(
      source, 0,
      [
        kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: max(longest, 1),
        kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
      ] as CFDictionary)
  }

  /// The photo's own, except what is no longer true of it. The camera's private notes are left out: they name the burst and the
  /// Live Photo the original belongs to.
  private static func facts(_ source: CGImageSource, _ made: CGImage, _ taken: Date, _ zone: TimeZone) -> [CFString: Any] {
    let own = properties(source)
    var out: [CFString: Any] = [kCGImageDestinationLossyCompressionQuality: quality, kCGImagePropertyOrientation: 1]
    for part in [kCGImagePropertyGPSDictionary, kCGImagePropertyIPTCDictionary] { out[part] = own[part] }
    var tiff = own[kCGImagePropertyTIFFDictionary] as? [CFString: Any] ?? [:]
    tiff[kCGImagePropertyTIFFOrientation] = 1
    out[kCGImagePropertyTIFFDictionary] = tiff
    var exif = own[kCGImagePropertyExifDictionary] as? [CFString: Any] ?? [:]
    exif[kCGImagePropertyExifPixelXDimension] = made.width
    exif[kCGImagePropertyExifPixelYDimension] = made.height
    if exif[kCGImagePropertyExifDateTimeOriginal] == nil {
      let text = DateFormatter()
      text.locale = Locale(identifier: "en_US_POSIX")
      text.calendar = Calendar(identifier: .gregorian)
      text.timeZone = zone
      text.dateFormat = "yyyy:MM:dd HH:mm:ss"
      exif[kCGImagePropertyExifDateTimeOriginal] = text.string(from: taken)
      text.dateFormat = "xxx"
      exif[kCGImagePropertyExifOffsetTimeOriginal] = text.string(from: taken)
    }
    out[kCGImagePropertyExifDictionary] = exif
    return out
  }
}
