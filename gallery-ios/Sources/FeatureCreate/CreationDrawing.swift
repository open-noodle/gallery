import CoreGraphics
import CoreModel
import CoreText
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Draws a creation, the same as the web's `creation-draw.ts`: small on its card, and large when it is saved.
public struct CreationDrawing: Sendable {
  /// The photo at this place of `Creation.Picture.drawn`, with at least this many pixels on its shorter side if it has them.
  public typealias Load = @Sendable (_ photo: Int, _ side: Int) async throws -> CGImage

  let picture: Creation.Picture
  let sizes: [Collage.Size]
  /// Nil for what has no page: a single photo, a flipbook and a film.
  let design: CollageMaker.Design?
  /// Places in `picture.drawn`, in the order of the frames.
  let order: [Int]
  /// The one the film maker will suggest. Nil when it is no film.
  let film: Film.Shape?

  /// `sizes` are the photos' shapes, of pictures at any scale. Nil without one for every photo.
  public init?(_ picture: Creation.Picture, sizes: [Collage.Size]) {
    guard !sizes.isEmpty, sizes.count == picture.drawn.count, sizes.allSatisfy({ $0.width > 0 && $0.height > 0 }) else { return nil }
    let page = picture.design(sizes)
    (self.picture, self.sizes, design, order) = (picture, sizes, page?.design, page?.order ?? Array(sizes.indices))
    film = picture.make == .film ? .suggested(for: picture.photos.map(\.forFilm.size)) : nil
  }

  /// Width by height. Of a flipbook, that of its first photo.
  public var ratio: Double { film.map { $0.size.width / $0.size.height } ?? design?.ratio ?? sizes[0].width / sizes[0].height }

  /// One photo in memory at a time. Of a flipbook, only the first. A film is as large as the preview of the film maker.
  @concurrent
  public func image(width: Double, _ load: Load) async throws -> CGImage {
    if let film { return try await poster(film, load) }
    let width = max(1, width.rounded()), height = max(1, (width / ratio).rounded())
    let context = try Self.context(Int(width), Int(height))
    context.translateBy(x: 0, y: height)
    context.scaleBy(x: 1, y: -1)
    if let design {
      let frames = Collage.frames(design.layout, count: order.count, page: design.page)
      let drawing = CollageDrawing(design, frames, width: width)
      drawing.begin(context, shadowDown: -1)
      for (index, photo) in order.enumerated() {
        let fill = max(frames[index].box.width / sizes[photo].width, frames[index].box.height / sizes[photo].height)
        drawing.photo(context, at: index, try await styled(photo, side(photo, scale: fill * drawing.scale), load), .start)
      }
      drawing.end(context)
      if picture.make == .thenAndNow { years(context, frames, scale: drawing.scale) }
    } else {
      let photo = try await styled(0, side(0, scale: width / sizes[0].width), load)
      context.interpolationQuality = .high
      // An image is drawn upwards from its lower edge.
      context.scaleBy(x: 1, y: -1)
      context.draw(photo, in: CGRect(x: 0, y: -height, width: width, height: height))
    }
    guard let image = context.makeImage() else { throw CollageDrawing.NoPicture() }
    return image
  }

  /// A strip of film in a square of 1 by 1, as in the web's `creation-design.ts`: two frames above each other, between two rows of holes.
  private static let filmStrip =
    [0.2, 0.7].flatMap { x in [0.2, 0.36, 0.52, 0.68].map { CGRect(x: x, y: $0, width: 0.1, height: 0.12) } }
    + [0.2, 0.52].map { CGRect(x: 0.36, y: $0, width: 0.28, height: 0.28) }

  /// The first picture of a film, with a strip of film in its upper right corner: nothing plays here.
  private func poster(_ shape: Film.Shape, _ load: Load) async throws -> CGImage {
    let pixels = Int((max(shape.size.width, shape.size.height) * FilmDrawing.preview).rounded(.up))
    let frame = try await FilmDrawing.frame(try await load(0, pixels), shape), context = try Self.context(frame.width, frame.height)
    let width = Double(frame.width), height = Double(frame.height), side = min(width, height) * 0.16
    context.draw(frame, in: CGRect(x: 0, y: 0, width: width, height: height))
    context.setFillColor(CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 0.6))
    // Upwards from the lower edge. The strip is the same upside down.
    let mark = CGRect(x: width - side * 1.35, y: height - side * 1.35, width: side, height: side)
    context.addPath(CGPath(roundedRect: mark, cornerWidth: side * 0.22, cornerHeight: side * 0.22, transform: nil))
    context.fillPath()
    context.setFillColor(CollageDrawing.color(0xFFFFFF))
    context.fill(Self.filmStrip.map { CGRect(x: mark.minX + $0.minX * side, y: mark.minY + $0.minY * side, width: $0.width * side, height: $0.height * side) })
    guard let image = context.makeImage() else { throw CollageDrawing.NoPicture() }
    return image
  }

  /// In full size, as the file of a photo.
  @concurrent
  public func jpeg(_ load: Load) async throws -> Data {
    let image = try await image(width: CollageDrawing.savedWidth(ratio), load), data = NSMutableData()
    guard let file = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { throw CollageDrawing.NoPicture() }
    CGImageDestinationAddImage(file, image, [kCGImageDestinationLossyCompressionQuality: CollageDrawing.quality] as CFDictionary)
    guard CGImageDestinationFinalize(file) else { throw CollageDrawing.NoPicture() }
    return data as Data
  }

  /// The photos of a flipbook, each cut to the shape of the first.
  @concurrent
  public func frames(_ load: Load) async throws -> [CGImage] {
    let (width, height) = Creation.Flipbook.size(sizes[0])
    var frames: [CGImage] = []
    for photo in order {
      let size = sizes[photo], scale = max(Double(width) / size.width, Double(height) / size.height)
      let image = try await styled(photo, side(photo, scale: scale), load), context = try Self.context(width, height)
      context.interpolationQuality = .high
      let drawn = CGSize(width: size.width * scale, height: size.height * scale)
      context.draw(image, in: CGRect(origin: CGPoint(x: (Double(width) - drawn.width) / 2, y: (Double(height) - drawn.height) / 2), size: drawn))
      guard let frame = context.makeImage() else { throw CollageDrawing.NoPicture() }
      frames.append(frame)
    }
    return frames
  }

  /// A flipbook as a file.
  @concurrent
  public static func gif(_ frames: [CGImage]) async throws -> Data {
    let images = try frames.map { frame in
      let context = try context(frame.width, frame.height)
      context.draw(frame, in: CGRect(x: 0, y: 0, width: frame.width, height: frame.height))
      guard let memory = context.data else { throw CollageDrawing.NoPicture() }
      // A row in memory can be longer than the picture is wide.
      let bytes = UnsafeRawBufferPointer(start: memory, count: context.bytesPerRow * frame.height)
      let pixels = (0..<frame.height).flatMap { bytes[$0 * context.bytesPerRow..<$0 * context.bytesPerRow + frame.width * 4] }
      return Gif.Image(width: frame.width, height: frame.height, pixels: pixels)
    }
    return Data(Gif.file(images, order: Creation.Flipbook.order(images.count), delay: Creation.Flipbook.delay))
  }

  private func side(_ photo: Int, scale: Double) -> Int { Int((min(sizes[photo].width, sizes[photo].height) * scale).rounded(.up)) }

  /// With the look, and no larger than it is drawn: a look then has fewer pixels to change.
  private func styled(_ photo: Int, _ side: Int, _ load: Load) async throws -> CGImage {
    try Task.checkCancellation()
    let image = try await load(photo, side)
    guard picture.look != .none else { return image }
    let scale = min(1, Double(side) / Double(max(1, min(image.width, image.height))))
    let width = max(1, Int((Double(image.width) * scale).rounded())), height = max(1, Int((Double(image.height) * scale).rounded()))
    let context = try Self.context(width, height)
    context.interpolationQuality = .high
    context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
    guard let memory = context.data else { throw CollageDrawing.NoPicture() }
    let count = context.bytesPerRow * height
    picture.look.apply(UnsafeMutableBufferPointer(start: memory.bindMemory(to: UInt8.self, capacity: count), count: count))
    guard let changed = context.makeImage() else { throw CollageDrawing.NoPicture() }
    return changed
  }

  private static func context(_ width: Int, _ height: Int) throws -> CGContext {
    guard let space = CGColorSpace(name: CGColorSpace.sRGB),
          let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
    else { throw CollageDrawing.NoPicture() }
    return context
  }

  /// The year on each photo of a then and now, on a pill at its lower left.
  private func years(_ context: CGContext, _ frames: [Collage.Frame], scale: Double) {
    context.saveGState()
    context.scaleBy(x: scale, y: scale)
    let font = CTFontCreateUIFontForLanguage(.emphasizedSystem, 44, nil) ?? CTFontCreateWithName("Helvetica-Bold" as CFString, 44, nil)
    let attributes = [kCTFontAttributeName: font, kCTForegroundColorAttributeName: CollageDrawing.color(0x18191C)] as CFDictionary
    for (index, photo) in order.enumerated() {
      let box = frames[index].box, year = String(picture.photos[photo].year)
      let line = CTLineCreateWithAttributedString(CFAttributedStringCreate(nil, year as CFString, attributes)!)
      var ascent: CGFloat = 0, descent: CGFloat = 0
      let text = CTLineGetTypographicBounds(line, &ascent, &descent, nil)
      let pill = CGRect(x: box.x + 24, y: box.y + box.height - 92, width: text + 48, height: 68)
      context.setFillColor(CollageDrawing.color(0xFFFFFF))
      context.addPath(CGPath(roundedRect: pill, cornerWidth: 34, cornerHeight: 34, transform: nil))
      context.fillPath()
      context.saveGState()
      context.translateBy(x: pill.minX + 24, y: pill.midY + (ascent - descent) / 2)
      context.scaleBy(x: 1, y: -1)
      context.textMatrix = .identity
      context.textPosition = .zero
      CTLineDraw(line, context)
      context.restoreGState()
    }
    context.restoreGState()
  }
}
