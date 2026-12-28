import CoreGraphics
import CoreModel
import Foundation

/// The pixels of a photo, to draw them another way. Without colour management, because the server and the browser work on the
/// encoded values, not on light.
public enum PhotoCanvas {
  /// Eight bits of red, green, blue and nothing, in the photo's own colour space.
  public static func canvas(_ source: CGImage, _ width: Int, _ height: Int) -> CGContext? {
    let own = source.colorSpace.flatMap { $0.model == .rgb && $0.supportsOutput ? $0 : nil }
    return CGContext(
      data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: own ?? CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
  }

  public static func colour(_ canvas: CGContext, _ adjust: ImageAdjust, _ region: UnitRect = .whole) {
    let painter = AdjustPainter(adjust, width: canvas.width, height: canvas.height, region: region)
    paint(canvas) { painter.paint($0, bytesPerRow: $1, rows: $2) }
  }

  /// Rows of the picture painted on every core at once.
  public static func paint(_ canvas: CGContext, _ body: @Sendable (UnsafeMutablePointer<UInt8>, Int, Range<Int>) -> Void) {
    guard let data = canvas.data else { return }
    let bytes = canvas.bytesPerRow, height = canvas.height, parts = min(ProcessInfo.processInfo.activeProcessorCount, 8)
    nonisolated(unsafe) let pixels = data.assumingMemoryBound(to: UInt8.self)
    DispatchQueue.concurrentPerform(iterations: parts) { part in
      body(pixels, bytes, (part * height / parts)..<((part + 1) * height / parts))
    }
  }

  /// A part of a photo, in its own pixels from the top left, drawn so large and in these colours.
  public static func part(_ source: CGImage, _ part: CGRect, width: Int, height: Int, _ adjust: ImageAdjust) -> CGImage? {
    guard part.width > 0, part.height > 0, let canvas = canvas(source, max(width, 1), max(height, 1)) else { return nil }
    let across = Double(canvas.width) / part.width, down = Double(canvas.height) / part.height
    canvas.interpolationQuality = .high
    // Its y goes up.
    canvas.draw(
      source,
      in: CGRect(
        x: -part.minX * across, y: (part.maxY - Double(source.height)) * down, width: Double(source.width) * across,
        height: Double(source.height) * down))
    if !adjust.hasNeutralColours { colour(canvas, adjust) }
    return canvas.makeImage()
  }
}
