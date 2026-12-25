import CoreGraphics
import CoreModel
import CoreText
import Foundation
import ImageIO
import UIEditing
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

  public static func isDark(_ background: UInt32) -> Bool {
    let red = Double(background >> 16 & 0xFF), green = Double(background >> 8 & 0xFF), blue = Double(background & 0xFF)
    return red * 0.299 + green * 0.587 + blue * 0.114 <= 140
  }

  /// Black or white, whichever can be read on the background.
  static func ink(on background: UInt32) -> UInt32 { isDark(background) ? 0xFFFFFF : 0x18191C }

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

  /// The part of a photo that its frame shows, with its look: worked out at the size it is drawn, so that a vignette is around the
  /// frame. `pixels` are those of a unit of the context.
  func part(_ image: CGImage, at index: Int, _ view: Collage.View, _ look: CollageMaker.LookChoice, pixels: Double = 1) -> CGImage? {
    let box = frames[index].box
    let crop = Collage.crop(Collage.Size(Double(image.width), Double(image.height)), in: box, view)
    return PhotoCanvas.part(
      image, CGRect(x: crop.x, y: crop.y, width: crop.width, height: crop.height), width: Int((box.width * scale * pixels).rounded()),
      height: Int((box.height * scale * pixels).rounded()), look.adjust)
  }

  /// Nil draws a gray place. `isPart` is what `part` made, which fills the frame.
  public func photo(_ context: CGContext, at index: Int, _ image: CGImage?, _ view: Collage.View, isPart: Bool = false) {
    let frame = frames[index]
    inFrame(context, frame) { box in
      if let rim = frame.rim {
        context.setFillColor(Self.color(design.background))
        context.fillEllipse(in: box.insetBy(dx: -rim, dy: -rim))
      }
      if let outline = frame.outline {
        context.addLines(between: outline.map { CGPoint(x: $0.x - frame.box.x + box.minX, y: $0.y - frame.box.y + box.minY) })
        context.closePath()
      } else if frame.isRound {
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
      // An image is drawn upwards from its lower edge.
      context.scaleBy(x: 1, y: -1)
      if isPart {
        context.draw(image, in: CGRect(x: box.minX, y: -box.maxY, width: box.width, height: box.height))
        return
      }
      let size = Collage.Size(Double(image.width), Double(image.height)), crop = Collage.crop(size, in: frame.box, view)
      let zoom = box.width / crop.width
      context.draw(
        image,
        in: CGRect(
          x: box.minX - crop.x * zoom, y: -(box.minY - crop.y * zoom) - size.height * zoom, width: size.width * zoom,
          height: size.height * zoom))
    }
  }

  /// The title, over everything.
  public func end(_ context: CGContext, shadowDown: Double) {
    guard let title = Title(design) else { return }
    context.saveGState()
    context.scaleBy(x: scale, y: scale)
    if title.hasShadow {
      context.setShadow(
        offset: CGSize(width: 0, height: title.size * 0.03 * scale * shadowDown), blur: title.size * 0.25 * scale,
        color: CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 0.55))
    }
    context.translateBy(x: title.middle.x - title.width * title.press / 2, y: title.middle.y + (title.ascent - title.descent) / 2)
    context.scaleBy(x: title.press, y: -1)
    context.textMatrix = .identity
    context.textPosition = .zero
    CTLineDraw(title.line, context)
    context.restoreGState()
  }

  /// The words of a page, as large as they fit, and where they are.
  struct Title {
    let line: CTLine
    /// Of the letters, in units of the page.
    let size: Double
    let middle: Collage.Point
    let width, ascent, descent: Double
    /// Fonts are not exactly as wide in every size: what is still too wide is pressed together.
    let press: Double
    /// Light letters on a photo have to be readable on a light one.
    let hasShadow: Bool

    init?(_ design: CollageMaker.Design) {
      let page = design.page
      guard page.hasTitle else { return nil }
      let box = page.titleBox, text = design.title.trimmingCharacters(in: .whitespacesAndNewlines), isFree = design.titlePlace == .free
      middle = isFree
        ? Collage.Point(x: design.titleAt.x * Collage.pageWidth, y: design.titleAt.y * page.height)
        : Collage.Point(x: box.x + box.width / 2, y: box.y + box.height / 2)
      let ink = design.titleColor ?? (isFree ? 0xFFFFFF : CollageDrawing.ink(on: design.background))
      // Its band is not as high as the largest letters on a low page.
      let wanted = isFree ? design.titleSize : min(design.titleSize, (box.height * 2) / 3)
      let wide = CTLineGetTypographicBounds(Self.line(text, wanted, design.titleFont, ink), nil, nil, nil)
      size = wide > box.width ? wanted * box.width / wide : wanted
      line = Self.line(text, size, design.titleFont, ink)
      var up: CGFloat = 0, down: CGFloat = 0
      width = CTLineGetTypographicBounds(line, &up, &down, nil)
      (ascent, descent) = (up, down)
      press = min(1, box.width / max(width, 1))
      hasShadow = isFree && !CollageDrawing.isDark(ink)
    }

    /// Where it is, in units of the page.
    var box: Collage.Box {
      Collage.Box(x: middle.x - width * press / 2, y: middle.y - size * 0.65, width: width * press, height: size * 1.3)
    }

    private static func line(_ text: String, _ size: Double, _ font: CollageMaker.TitleFont, _ ink: UInt32) -> CTLine {
      let attributes = [kCTFontAttributeName: CollageDrawing.font(font, size), kCTForegroundColorAttributeName: CollageDrawing.color(ink)] as CFDictionary
      return CTLineCreateWithAttributedString(CFAttributedStringCreate(nil, text as CFString, attributes)!)
    }
  }

  /// Letters a font does not have are taken from another one, as everywhere on the device.
  static func font(_ font: CollageMaker.TitleFont, _ size: Double) -> CTFont {
    let name = switch font {
    case .plain: "Helvetica-Bold"
    case .serif: "Georgia-Bold"
    case .hand: "BradleyHandITCTT-Bold"
    case .typed: "CourierNewPS-BoldMT"
    }
    return (font == .plain ? CTFontCreateUIFontForLanguage(.emphasizedSystem, size, nil) : nil) ?? CTFontCreateWithName(name as CFString, size, nil)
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
  static func jpeg(
    _ maker: CollageMaker, _ marks: [MarkupMark] = [], _ picture: @Sendable (CreatePhoto, Int) async throws -> CGImage
  ) async throws -> Data {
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
      let look = maker.look(of: id)
      let image = try await picture(photo, side(of: photo, in: frames[index], view, scale: drawing.scale))
      if look.look != nil, let part = drawing.part(image, at: index, view, look) {
        drawing.photo(context, at: index, part, view, isPart: true)
      } else {
        drawing.photo(context, at: index, image, view)
      }
    }
    drawing.end(context, shadowDown: -1)
    MarkupDrawing.lay(marks, CollageModel.canvas(width, height), in: context)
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
