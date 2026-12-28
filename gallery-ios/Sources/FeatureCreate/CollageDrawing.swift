import CoreGraphics
import CoreModel
import CoreText
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Draws a collage, the same as the web's `collage-draw.ts`. The page on screen and the saved photo are one drawing at two scales.
/// In parts, so that a large photo need not stay in memory after it is drawn: `begin`, each photo, `end`.
public struct CollageDrawing {
  /// Pixels of the saved photo's longer side: sharp in print.
  public static let savedSide = 3200.0
  static let quality = 0.92

  let design: CollageMaker.Design
  let frames: [Collage.Frame]
  /// Pixels of a unit of the page.
  let scale: Double

  public init(_ design: CollageMaker.Design, _ frames: [Collage.Frame], width: Double) {
    self.design = design
    self.frames = frames
    scale = width / Collage.pageWidth
  }

  public static func savedWidth(_ ratio: Double) -> Double { (ratio >= 1 ? savedSide : savedSide * ratio).rounded() }

  /// Black or white, whichever can be read on the background.
  public static func isDark(_ background: UInt32) -> Bool {
    let red = Double(background >> 16 & 0xFF), green = Double(background >> 8 & 0xFF), blue = Double(background & 0xFF)
    return red * 0.299 + green * 0.587 + blue * 0.114 <= 140
  }

  static func color(_ rgb: UInt32) -> CGColor {
    CGColor(srgbRed: CGFloat(rgb >> 16 & 0xFF) / 255, green: CGFloat(rgb >> 8 & 0xFF) / 255, blue: CGFloat(rgb & 0xFF) / 255, alpha: 1)
  }

  /// The background, and all paper: a strip's lies under several photos. The context's origin is at the top left, and stays there;
  /// `shadowDown` is which way its shadows fall, which no transform changes.
  public func begin(_ context: CGContext, shadowDown: Double) {
    context.interpolationQuality = .high
    context.setFillColor(Self.color(design.background))
    context.fill(CGRect(x: 0, y: 0, width: Collage.pageWidth * scale, height: (design.page.height + 1) * scale))
    for frame in frames {
      guard let paper = frame.paper else { continue }
      inFrame(context, frame) { box in
        context.setShadow(
          offset: CGSize(width: 0, height: 5 * scale * shadowDown), blur: 16 * scale, color: CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 0.28))
        context.setFillColor(Self.color(0xFFFFFF))
        context.fill(
          CGRect(
            x: box.minX - paper.edge, y: box.minY - paper.edge, width: box.width + 2 * paper.edge,
            height: box.height + paper.edge + paper.bottom))
      }
    }
  }

  /// Nil draws a gray place.
  public func photo(_ context: CGContext, at index: Int, _ image: CGImage?, _ view: Collage.View) {
    let frame = frames[index]
    inFrame(context, frame) { box in
      if frame.isRound {
        context.addEllipse(in: box)
      } else {
        let radius = frame.isSquare ? 0 : min(design.corners, box.width / 2, box.height / 2)
        context.addPath(CGPath(roundedRect: box, cornerWidth: radius, cornerHeight: radius, transform: nil))
      }
      context.clip()
      guard let image else {
        context.setFillColor(CGColor(srgbRed: 0.5, green: 0.5, blue: 0.5, alpha: 0.3))
        context.fill(box)
        return
      }
      let size = Collage.Size(Double(image.width), Double(image.height)), crop = Collage.crop(size, in: frame.box, view)
      let zoom = box.width / crop.width
      // An image is drawn upwards from its lower edge.
      context.scaleBy(x: 1, y: -1)
      context.draw(
        image,
        in: CGRect(
          x: box.minX - crop.x * zoom, y: -(box.minY - crop.y * zoom) - size.height * zoom, width: size.width * zoom,
          height: size.height * zoom))
    }
  }

  public func end(_ context: CGContext) {
    guard design.page.hasTitle else { return }
    let box = design.page.titleBox, text = design.title.trimmingCharacters(in: .whitespacesAndNewlines)
    var size = 60.0, line = Self.line(text, size, design.background)
    while size > 18, CTLineGetTypographicBounds(line, nil, nil, nil) > box.width {
      size -= 2
      line = Self.line(text, size, design.background)
    }
    var ascent: CGFloat = 0, descent: CGFloat = 0
    let width = CTLineGetTypographicBounds(line, &ascent, &descent, nil)
    // One that is still too long is pressed together, as a browser does.
    let press = min(1, box.width / max(width, 1))
    context.saveGState()
    context.scaleBy(x: scale, y: scale)
    context.translateBy(x: box.x + box.width / 2 - width * press / 2, y: box.y + box.height / 2 + (ascent - descent) / 2)
    context.scaleBy(x: press, y: -1)
    context.textMatrix = .identity
    context.textPosition = .zero
    CTLineDraw(line, context)
    context.restoreGState()
  }

  private static func line(_ text: String, _ size: Double, _ background: UInt32) -> CTLine {
    let font = CTFontCreateUIFontForLanguage(.emphasizedSystem, size, nil) ?? CTFontCreateWithName("Helvetica-Bold" as CFString, size, nil)
    let ink = color(isDark(background) ? 0xFFFFFF : 0x18191C)
    let attributes = [kCTFontAttributeName: font, kCTForegroundColorAttributeName: ink] as CFDictionary
    return CTLineCreateWithAttributedString(CFAttributedStringCreate(nil, text as CFString, attributes)!)
  }

  /// With the origin at the middle of a frame, turned with it, in units of the page.
  private func inFrame(_ context: CGContext, _ frame: Collage.Frame, _ draw: (CGRect) -> Void) {
    let box = frame.box
    context.saveGState()
    context.scaleBy(x: scale, y: scale)
    context.translateBy(x: box.x + box.width / 2, y: box.y + box.height / 2)
    context.rotate(by: frame.turn * .pi / 180)
    draw(CGRect(x: -box.width / 2, y: -box.height / 2, width: box.width, height: box.height))
    context.restoreGState()
  }

  // MARK: The saved photo

  /// Pixels a photo needs on its shorter side to be sharp in its frame.
  static func side(of photo: CreatePhoto, in frame: Collage.Frame, _ view: Collage.View, scale: Double) -> Int {
    let size = photo.size
    let fill = max(frame.box.width / size.width, frame.box.height / size.height)
    return Int((min(size.width, size.height) * fill * view.zoom * scale).rounded(.up))
  }

  /// One photo in memory at a time.
  @concurrent
  static func jpeg(_ maker: CollageMaker, _ picture: @Sendable (CreatePhoto, Int) async throws -> CGImage) async throws -> Data {
    let width = savedWidth(maker.design.ratio), height = (width / maker.design.ratio).rounded(), frames = maker.frames
    let drawing = CollageDrawing(maker.design, frames, width: width)
    guard let space = CGColorSpace(name: CGColorSpace.sRGB),
          let context = CGContext(
            data: nil, width: Int(width), height: Int(height), bitsPerComponent: 8, bytesPerRow: 0, space: space,
            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
    else { throw NoPicture() }
    context.translateBy(x: 0, y: height)
    context.scaleBy(x: 1, y: -1)
    drawing.begin(context, shadowDown: -1)
    for (index, id) in maker.chosen.enumerated() {
      try Task.checkCancellation()
      guard let photo = maker.photos.first(where: { $0.id == id }) else { throw NoPicture() }
      let view = maker.view(of: id)
      drawing.photo(context, at: index, try await picture(photo, side(of: photo, in: frames[index], view, scale: drawing.scale)), view)
    }
    drawing.end(context)
    let data = NSMutableData()
    guard let image = context.makeImage(),
          let file = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil)
    else { throw NoPicture() }
    CGImageDestinationAddImage(file, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
    guard CGImageDestinationFinalize(file) else { throw NoPicture() }
    return data as Data
  }

  struct NoPicture: Error {}
}
