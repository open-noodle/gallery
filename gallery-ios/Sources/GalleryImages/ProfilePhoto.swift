import CoreGraphics
import Foundation
import ImageIO

/// The user's own picture.
public enum ProfilePhoto {
  /// As the Flutter app sends it.
  static let longest = 1_024

  /// A photo the user picked, as what is sent. Nil when it is none. Off the main thread.
  public static func jpeg(_ data: Data) -> Data? {
    guard let whole = try? Decode.picture(data, side: longest, isSquare: false, .original) else { return nil }
    let scale = min(1, Double(longest) / Double(max(whole.width, whole.height)))
    let width = max(1, Int(Double(whole.width) * scale)), height = max(1, Int(Double(whole.height) * scale))
    // Opaque: the server refuses transparent pixels.
    guard let context = Bitmap.context(width, height) else { return nil }
    context.setFillColor(CGColor(gray: 1, alpha: 1))
    context.fill(CGRect(x: 0, y: 0, width: width, height: height))
    context.interpolationQuality = .high
    context.draw(whole, in: CGRect(x: 0, y: 0, width: width, height: height))
    let out = NSMutableData()
    guard let image = context.makeImage(), let target = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil) else {
      return nil
    }
    CGImageDestinationAddImage(target, image, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
    return CGImageDestinationFinalize(target) ? out as Data : nil
  }

  /// What the server sent, as it is shown. Nil when it is none.
  public static func image(_ data: Data, side: Int = 240) -> CGImage? { try? Decode.picture(data, side: side, isSquare: true, .preview) }
}
