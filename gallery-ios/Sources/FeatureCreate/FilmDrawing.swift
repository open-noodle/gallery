import CoreGraphics
import CoreImage
import CoreModel
import CoreText
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Draws a film, the same as the web's `film-draw.ts`: the preview, and the title the server lays over the film.
/// Every context has its origin at the top left.
enum FilmDrawing {
  /// The preview is this much smaller than the film.
  static let preview = 0.5

  struct NoPicture: Error {}

  // MARK: What does not move

  /// One photo in the frame of the film. It fills it, or is shown whole over a blurred copy of itself.
  @concurrent
  static func frame(_ photo: CGImage, _ shape: Film.Shape) async throws -> CGImage {
    let size = Collage.Size(shape.size.width * preview, shape.size.height * preview), own = Collage.Size(Double(photo.width), Double(photo.height))
    let context = try context(size, isOpaque: true)
    if Film.fills(size, with: own) {
      draw(photo, own, max, size, context)
    } else {
      let eighth = Collage.Size(size.width / 8, size.height / 8), small = try Self.context(eighth, isOpaque: true)
      draw(photo, own, max, eighth, small)
      draw(try blurred(try image(small), size), in: CGRect(x: 0, y: 0, width: size.width, height: size.height), context)
      context.setFillColor(black(0.25))
      context.fill(CGRect(x: 0, y: 0, width: size.width, height: size.height))
      draw(photo, own, min, size, context)
    }
    return try image(context)
  }

  // A CIContext may be used from any thread.
  private nonisolated(unsafe) static let blur = CIContext(options: [.workingColorSpace: NSNull(), .outputColorSpace: NSNull()])

  /// As soft as the server makes it, and as large as `size`.
  private static func blurred(_ small: CGImage, _ size: Collage.Size) throws -> CGImage {
    let box = CGRect(x: 0, y: 0, width: size.width, height: size.height)
    let soft = CIImage(cgImage: small).clampedToExtent().applyingGaussianBlur(sigma: 6 * preview)
      .transformed(by: CGAffineTransform(scaleX: size.width / Double(small.width), y: size.height / Double(small.height)))
    guard let image = blur.createCGImage(soft, from: box, format: .RGBA8, colorSpace: small.colorSpace) else { throw NoPicture() }
    return image
  }

  /// The title in the shape of the film, `scale` as large, on nothing.
  static func title(_ text: String, _ shape: Film.Shape, scale: Double) throws -> CGImage {
    let size = shape.size, width = size.width * 0.84
    var letter = min(size.width, size.height) / 8, lines: [String]
    repeat {
      lines = Film.lines(of: text, width: width) { CTLineGetTypographicBounds(line($0, letter), nil, nil, nil) }
      letter *= 0.92
    } while lines.count > 3 && letter > size.height / 60
    letter /= 0.92

    let context = try context(Collage.Size(size.width * scale, size.height * scale), isOpaque: false)
    context.scaleBy(x: scale, y: scale)
    // Whatever the photo, the letters can be read.
    let middle = CGPoint(x: size.width / 2, y: size.height / 2)
    guard let shade = CGGradient(colorsSpace: CGColorSpace(name: CGColorSpace.sRGB), colors: [black(0.45), black(0.15)] as CFArray, locations: [0, 1])
    else { throw NoPicture() }
    context.drawRadialGradient(
      shade, startCenter: middle, startRadius: 0, endCenter: middle, endRadius: max(size.width, size.height) / 1.6, options: .drawsAfterEndLocation)
    for (index, text) in lines.enumerated() {
      let line = line(text, letter)
      var ascent: CGFloat = 0, descent: CGFloat = 0
      let wide = CTLineGetTypographicBounds(line, &ascent, &descent, nil)
      // One word that is too long is pressed together, as a browser does.
      let press = min(1, width / max(wide, 1)), y = middle.y + (Double(index) - Double(lines.count - 1) / 2) * letter * 1.2
      context.saveGState()
      context.translateBy(x: middle.x - wide * press / 2, y: y + (ascent - descent) / 2)
      context.scaleBy(x: press, y: -1)
      context.textMatrix = .identity
      context.textPosition = .zero
      CTLineDraw(line, context)
      context.restoreGState()
    }
    return try image(context)
  }

  /// For the server, which lays it over the film.
  @concurrent
  static func titleFile(_ text: String, _ shape: Film.Shape) async throws -> Data {
    let data = NSMutableData()
    guard let file = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil) else { throw NoPicture() }
    CGImageDestinationAddImage(file, try title(text, shape, scale: 1), nil)
    guard CGImageDestinationFinalize(file) else { throw NoPicture() }
    return data as Data
  }

  // MARK: The film

  /// What lies on what. A video that plays is between them.
  struct Layers: OptionSet {
    let rawValue: Int
    static let lower = Self(rawValue: 1), upper = Self(rawValue: 2), over = Self(rawValue: 4)
    static let all: Self = [.lower, .upper, .over]
  }

  /// As it looks at `time`. A photo that is not here yet is black. `still`: videos, which move by themselves and so do not zoom.
  static func draw(
    _ film: Film, frames: [CGImage?], still: Set<Int> = [], title: CGImage?, at time: Double, layers: Layers = .all, _ context: CGContext, _ size: CGSize
  ) {
    let all = CGRect(origin: .zero, size: size)
    if layers.contains(.lower) {
      context.setFillColor(black(1))
      context.fill(all)
    }
    context.saveGState()
    context.clip(to: all)
    context.interpolationQuality = .medium
    for (place, shot) in film.shots(at: time).enumerated() where layers.contains(place == 0 ? .lower : .upper) && frames.indices.contains(shot.index) {
      guard let frame = frames[shot.index] else { continue }
      let zoom = still.contains(shot.index) ? 1 : shot.zoom
      context.setAlpha(shot.opacity)
      draw(frame, in: all.insetBy(dx: size.width * (1 - zoom) / 2, dy: size.height * (1 - zoom) / 2), context)
    }
    guard layers.contains(.over) else { return context.restoreGState() }
    if let title {
      context.setAlpha(film.title(at: time))
      draw(title, in: all, context)
    }
    context.restoreGState()
    context.setFillColor(black(1 - film.light(at: time)))
    context.fill(all)
  }

  // MARK: Tools

  private static func black(_ alpha: Double) -> CGColor { CGColor(srgbRed: 0, green: 0, blue: 0, alpha: alpha) }

  private static func line(_ text: String, _ size: Double) -> CTLine {
    let font = CTFontCreateUIFontForLanguage(.emphasizedSystem, size, nil) ?? CTFontCreateWithName("Helvetica-Bold" as CFString, size, nil)
    let attributes = [kCTFontAttributeName: font, kCTForegroundColorAttributeName: CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1)] as CFDictionary
    return CTLineCreateWithAttributedString(CFAttributedStringCreate(nil, text as CFString, attributes)!)
  }

  /// In the middle: with `max` it fills the frame, with `min` it is whole.
  private static func draw(
    _ photo: CGImage, _ size: Collage.Size, _ choose: (Double, Double) -> Double, _ frame: Collage.Size, _ context: CGContext
  ) {
    let scale = choose(frame.width / size.width, frame.height / size.height), width = size.width * scale, height = size.height * scale
    draw(photo, in: CGRect(x: (frame.width - width) / 2, y: (frame.height - height) / 2, width: width, height: height), context)
  }

  /// An image is drawn upwards from its lower edge.
  private static func draw(_ image: CGImage, in box: CGRect, _ context: CGContext) {
    context.saveGState()
    context.translateBy(x: box.minX, y: box.maxY)
    context.scaleBy(x: 1, y: -1)
    context.draw(image, in: CGRect(origin: .zero, size: box.size))
    context.restoreGState()
  }

  private static func context(_ size: Collage.Size, isOpaque: Bool) throws -> CGContext {
    let width = Int(size.width.rounded()), height = Int(size.height.rounded())
    guard let space = CGColorSpace(name: CGColorSpace.sRGB),
          let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
            bitmapInfo: (isOpaque ? CGImageAlphaInfo.noneSkipLast : .premultipliedLast).rawValue)
    else { throw NoPicture() }
    context.interpolationQuality = .high
    context.translateBy(x: 0, y: Double(height))
    context.scaleBy(x: 1, y: -1)
    return context
  }

  private static func image(_ context: CGContext) throws -> CGImage {
    guard let image = context.makeImage() else { throw NoPicture() }
    return image
  }
}
