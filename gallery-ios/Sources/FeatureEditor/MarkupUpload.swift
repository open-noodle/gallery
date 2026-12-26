import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import UIEditing

extension MarkupDrawing {
  /// The largest picture the server takes, along its long edge and as base64.
  static let mostEdge = 4096
  static let mostLetters = 4_400_000

  /// The marks with the pictures of them that the server lays on the photo: only this device has the fonts. Nil when they
  /// cannot be drawn. `view` is of the photo's own shape, `longest` its long edge in pixels.
  static func upload(_ marks: [MarkupMark], _ view: MarkupView, longest: Int, mostLetters: Int = mostLetters) -> MarkupUpload? {
    let edge = min(longest, mostEdge)
    var highlight: Data?
    if marks.contains(where: \.darkens) {
      highlight = png(marks, view, .highlight, edge, mostLetters)
      if highlight == nil { return nil }
    }
    guard let ink = png(marks, view, .ink, edge, mostLetters) else { return nil }
    return MarkupUpload(marks: marks, bends: marks.map { LensBend.all($0, view) }, highlight: highlight, ink: ink)
  }

  /// One layer on the whole photo before all its edits, smaller where it would be too much for the server.
  private static func png(_ marks: [MarkupMark], _ view: MarkupView, _ layer: Layer, _ longest: Int, _ mostLetters: Int) -> Data? {
    var edge = Double(longest)
    while edge >= 1 {
      let made: Data? = autoreleasepool { picture(marks, view, layer, edge).flatMap(encoded) }
      guard let made else { return nil }
      if (made.count + 2) / 3 * 4 <= mostLetters { return made }
      edge *= 0.75
    }
    return nil
  }

  private static func encoded(_ image: CGImage) -> Data? {
    let out = NSMutableData()
    guard let file = CGImageDestinationCreateWithData(out, "public.png" as CFString, 1, nil) else { return nil }
    CGImageDestinationAddImage(file, image, nil)
    return CGImageDestinationFinalize(file) ? out as Data : nil
  }
}
